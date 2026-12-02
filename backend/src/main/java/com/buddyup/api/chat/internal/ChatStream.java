package com.buddyup.api.chat.internal;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
class ChatStream {
	private static final Logger LOGGER = LoggerFactory.getLogger(ChatStream.class);
	private static final long HEARTBEAT = TimeUnit.SECONDS.toNanos(15);
	private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
	private final ChatService chats;
	private final Semaphore capacity;
	private final long pollMillis;
	private final Timer openingTime;

	ChatStream(ChatService chats, MeterRegistry meters, @Value("${buddyup.chat.max-streams:128}") int maxStreams,
			@Value("${buddyup.chat.poll-ms:1000}") long pollMillis) {
		this.chats = chats;
		this.capacity = new Semaphore(maxStreams);
		this.pollMillis = pollMillis;
		Gauge.builder("buddyup.chat.streams.active", capacity, semaphore -> maxStreams - semaphore.availablePermits())
				.description("Chat event streams occupying a connection slot on this instance")
				.register(meters);
		this.openingTime = Timer.builder("buddyup.chat.stream.open")
				.description("Server time to accept a chat event stream")
				.register(meters);
	}

	SseEmitter open(Supplier<UUID> account, UUID interaction, String lastEventId) {
		long startedAt = System.nanoTime();
		UUID actor = account.get();
		Long after = parseCursor(interaction, lastEventId);
		var snapshot = chats.events(actor, interaction, after);
		long start = after == null ? snapshot.latest() : after;
		if (start > snapshot.latest()) throw ChatFailure.invalid();
		if (snapshot.hasGapAfter(start)) throw ChatFailure.conflict("REPLAY_REQUIRED");
		if (!capacity.tryAcquire()) throw new ChatFailure(HttpStatus.SERVICE_UNAVAILABLE, "STREAM_UNAVAILABLE");
		var emitter = new SseEmitter(60_000L);
		var finished = new AtomicBoolean();
		emitter.onCompletion(() -> finished.set(true));
		emitter.onTimeout(() -> {
			finished.set(true);
			emitter.complete();
		});
		emitter.onError(error -> finished.set(true));
		try {
			workers.execute(() -> stream(account, interaction, snapshot.state(), start, emitter, finished));
		} catch (RejectedExecutionException unavailable) {
			capacity.release();
			throw unavailable;
		}
		openingTime.record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
		return emitter;
	}

	private void stream(Supplier<UUID> account, UUID interaction, ChatView state, long cursor, SseEmitter emitter,
			AtomicBoolean finished) {
		try {
			var resource = Map.of("resourceId", interaction);
			var snapshot = chats.events(account.get(), interaction, cursor);
			if (snapshot.hasGapAfter(cursor)) {
				emitter.send(SseEmitter.event().name("reset").data(resource));
				return;
			}
			send(emitter, "ready", interaction, cursor, resource);
			long lastDelivery = System.nanoTime();
			while (!finished.get()) {
				if (!state.equals(snapshot.state())) {
					emitter.send(SseEmitter.event().name("window.changed").data(resource));
					state = snapshot.state();
					lastDelivery = System.nanoTime();
				}
				if (snapshot.hasGapAfter(cursor)) {
					emitter.send(SseEmitter.event().name("reset").data(resource));
					return;
				}
				for (long change : snapshot.changes()) {
					if (change != cursor + 1) {
						emitter.send(SseEmitter.event().name("reset").data(resource));
						return;
					}
					send(emitter, "resource.changed", interaction, change, resource);
					cursor = change;
					lastDelivery = System.nanoTime();
				}
				if (System.nanoTime() - lastDelivery >= HEARTBEAT) {
					emitter.send(SseEmitter.event().comment("heartbeat"));
					lastDelivery = System.nanoTime();
				}
				if (cursor == snapshot.latest()) Thread.sleep(pollMillis);
				if (!finished.get()) snapshot = chats.events(account.get(), interaction, cursor);
			}
		} catch (IOException | IllegalStateException disconnected) {
			finished.set(true);
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		} catch (RuntimeException failure) {
			// Session and visibility checks are reapplied after headers have been sent.
			if (!(failure instanceof ChatFailure)) {
				LOGGER.debug("Chat stream closed ({})", failure.getClass().getSimpleName());
			}
		} finally {
			capacity.release();
			if (!finished.get()) emitter.complete();
		}
	}

	private Long parseCursor(UUID interaction, String raw) {
		if (raw == null) return null;
		String prefix = "chat:" + interaction + ":";
		if (!raw.startsWith(prefix)) throw ChatFailure.invalid();
		String position = raw.substring(prefix.length());
		if (!position.matches("0|[1-9][0-9]{0,18}")) throw ChatFailure.invalid();
		try {
			return Long.parseLong(position);
		} catch (NumberFormatException invalid) {
			throw ChatFailure.invalid();
		}
	}

	private void send(SseEmitter emitter, String name, UUID interaction, long change, Object resource) throws IOException {
		emitter.send(SseEmitter.event().name(name).id("chat:" + interaction + ":" + change).data(resource));
	}

	@PreDestroy
	void stop() {
		workers.shutdownNow();
	}
}
