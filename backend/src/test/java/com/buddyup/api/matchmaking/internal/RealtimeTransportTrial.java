package com.buddyup.api.matchmaking.internal;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.buddyup.api.accounts.ActiveAccountSession;

@Profile("realtime-transport-trial")
@RestController
@RequestMapping("/_test/realtime/{kind}/{resourceId}")
class RealtimeTransportTrial {
	private final JdbcTemplate jdbc;
	private final ActiveAccountSession accounts;
	private final PublicationService publications;
	private final InteractionController interactions;
	private final PublicationErrorHandler errors;
	private final ExecutorService streams = Executors.newVirtualThreadPerTaskExecutor();

	RealtimeTransportTrial(JdbcTemplate jdbc, ActiveAccountSession accounts, PublicationService publications,
			InteractionController interactions, PublicationErrorHandler errors) {
		this.jdbc = jdbc;
		this.accounts = accounts;
		this.publications = publications;
		this.interactions = interactions;
		this.errors = errors;
	}

	void createTrialTables() {
		jdbc.execute("""
				create table buddyup.realtime_trial_head (
				    kind text not null, resource_id uuid not null, last_cursor bigint not null,
				    primary key (kind, resource_id)
				)
				""");
		jdbc.execute("""
				create table buddyup.realtime_trial_event (
				    kind text not null, resource_id uuid not null, cursor_id bigint not null,
				    primary key (kind, resource_id, cursor_id)
				)
				""");
	}

	@PostMapping("/changes")
	@Transactional
	ResponseEntity<Void> appendChange(@PathVariable Kind kind, @PathVariable UUID resourceId, HttpServletRequest request) {
		authorize(kind, resourceId, request, true);
		jdbc.update("""
				with reserved as (
				    insert into buddyup.realtime_trial_head as h (kind, resource_id, last_cursor) values (?, ?, 1)
				    on conflict (kind, resource_id) do update set last_cursor = h.last_cursor + 1
				    returning kind, resource_id, last_cursor
				)
				insert into buddyup.realtime_trial_event (kind, resource_id, cursor_id)
				select kind, resource_id, last_cursor from reserved
				""", kind.name(), resourceId);
		return ResponseEntity.noContent().build();
	}

	@GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> subscribe(@PathVariable Kind kind, @PathVariable UUID resourceId,
			@RequestHeader(name = "Last-Event-ID", required = false) String lastEventId, HttpServletRequest request) {
		authorize(kind, resourceId, request, false);
		var topic = new Topic(kind, resourceId);
		long cursor = resumeFrom(topic, lastEventId);
		var emitter = new SseEmitter(Duration.ofSeconds(20).toMillis());
		var job = streams.submit(() -> {
			try {
				stream(topic, cursor, request, emitter);
				emitter.complete();
			} catch (IOException disconnected) {
				// The servlet container handles the connection closing during an SSE write.
			} catch (RuntimeException failure) {
				emitter.completeWithError(failure);
			}
		});
		emitter.onCompletion(() -> job.cancel(true));
		emitter.onTimeout(() -> job.cancel(true));
		return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).cacheControl(CacheControl.noStore())
				.body(emitter);
	}

	@PreDestroy
	void stopStreams() {
		streams.shutdownNow();
	}

	private void stream(Topic topic, long start, HttpServletRequest request, SseEmitter emitter) throws IOException {
		if (!stillAuthorized(topic, request)) return;
		write(emitter, "ready", topic, start);
		long cursor = start;
		long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
		long heartbeat = System.nanoTime();
		while (System.nanoTime() < deadline && stillAuthorized(topic, request)) {
			var available = jdbc.queryForList("""
					select cursor_id from buddyup.realtime_trial_event
					where kind = ? and resource_id = ? and cursor_id > ? order by cursor_id limit 32
					""", Long.class, topic.kind().name(), topic.resourceId(), cursor);
			if (!available.isEmpty() && !stillAuthorized(topic, request)) return;
			for (long event : available) {
				if (event != cursor + 1) {
					emitter.send(SseEmitter.event().name("reset").data("{}"));
					return;
				}
				write(emitter, "resource.changed", topic, event);
				cursor = event;
			}
			if (System.nanoTime() - heartbeat >= Duration.ofSeconds(1).toNanos()) {
				emitter.send(SseEmitter.event().comment("heartbeat"));
				heartbeat = System.nanoTime();
			}
			try {
				Thread.sleep(50);
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	private boolean stillAuthorized(Topic topic, HttpServletRequest request) {
		try {
			authorize(topic.kind(), topic.resourceId(), request, false);
			return true;
		} catch (RuntimeException accessLost) {
			return false;
		}
	}

	private void authorize(Kind kind, UUID resourceId, HttpServletRequest request, boolean command) {
		if (kind == Kind.INTERACTION) {
			if (command) accounts.activeAccount(request, true);
			interactions.getInteraction(resourceId, request);
			return;
		}
		var actor = accounts.activeAccount(request, command);
		var publication = publications.getPublication(actor, resourceId);
		if (command && !publication.ownerId().equals(actor)) {
			throw new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		}
	}

	private long resumeFrom(Topic topic, String lastEventId) {
		var bounds = jdbc.query("""
				select h.last_cursor, coalesce((
				    select e.cursor_id from buddyup.realtime_trial_event e
				    where e.kind = h.kind and e.resource_id = h.resource_id order by e.cursor_id limit 1
				), h.last_cursor + 1) as first_cursor
				from buddyup.realtime_trial_head h
				where h.kind = ? and h.resource_id = ?
				""", (row, index) -> new Bounds(row.getLong("last_cursor"), row.getLong("first_cursor")),
				topic.kind().name(), topic.resourceId()).stream().findFirst().orElse(new Bounds(0, 1));
		if (lastEventId == null) return bounds.last();
		String prefix = topic.prefix();
		if (!lastEventId.startsWith(prefix)) throw PublicationFailure.invalid();
		long cursor;
		try {
			cursor = Long.parseLong(lastEventId.substring(prefix.length()));
		} catch (NumberFormatException invalid) {
			throw PublicationFailure.invalid();
		}
		if (cursor < 0 || cursor > bounds.last()) throw PublicationFailure.invalid();
		if (cursor < bounds.first() - 1) throw new PublicationFailure(HttpStatus.CONFLICT, "REPLAY_REQUIRED");
		return cursor;
	}

	private void write(SseEmitter emitter, String eventName, Topic topic, long sequence) throws IOException {
		emitter.send(SseEmitter.event().id(topic.prefix() + sequence).name(eventName)
				.data(Map.of("resourceId", topic.resourceId()), MediaType.APPLICATION_JSON));
	}

	@ExceptionHandler(PublicationFailure.class)
	ResponseEntity<ProblemDetail> handlePublicationFailure(PublicationFailure failure) {
		return errors.handlePublicationFailure(failure);
	}

	enum Kind { PUBLICATION, INTERACTION }
	private record Bounds(long last, long first) {}
	private record Topic(Kind kind, UUID resourceId) {
		String prefix() { return kind + ":" + resourceId + ":"; }
	}
}
