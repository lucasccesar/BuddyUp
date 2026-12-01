package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.matchmaking.EncounterDeadlineReminder;
import com.buddyup.api.tasks.TaskHandler;
import com.buddyup.api.tasks.TaskOrigin;
import com.buddyup.api.tasks.TaskQueue;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class EncounterLifecycle implements TaskHandler {
	private static final String TASK_TYPE = "matchmaking.lifecycle";
	private static final OffsetDateTime EXPIRATION_TASK_LIMIT = OffsetDateTime.parse("9999-12-31T23:59:59Z");

	private final JdbcTemplate jdbc;
	private final PublicationRepository publications;
	private final AvailabilityRepository availabilities;
	private final ActivePlayers accounts;
	private final ApplicationEventPublisher events;
	private final TaskQueue tasks;
	private final ObjectMapper json;
	private final Clock clock;

	EncounterLifecycle(JdbcTemplate jdbc, PublicationRepository publications, AvailabilityRepository availabilities,
			ActivePlayers accounts, ApplicationEventPublisher events, TaskQueue tasks, ObjectMapper json, Clock clock) {
		this.jdbc = jdbc;
		this.publications = publications;
		this.availabilities = availabilities;
		this.accounts = accounts;
		this.events = events;
		this.tasks = tasks;
		this.json = json;
		this.clock = clock;
	}

	@Transactional(propagation = Propagation.MANDATORY)
	void schedule(Kind kind, UUID resource, long cycle, OffsetDateTime expiresAt) {
		enqueue(kind, resource, cycle, Action.REMIND, expiresAt.minus(kind.reminderLead), expiresAt);
		enqueue(kind, resource, cycle, Action.EXPIRE, expiresAt, EXPIRATION_TASK_LIMIT);
	}

	private void enqueue(Kind kind, UUID id, long cycle, Action action, OffsetDateTime runAt, OffsetDateTime taskDeadline) {
		var payload = json.createObjectNode().put("kind", kind.name()).put("resourceId", id.toString())
				.put("cycle", cycle).put("action", action.name());
		tasks.enqueueAt(TASK_TYPE, kind + ":" + id + ":" + cycle + ":" + action, payload,
				new TaskOrigin("matchmaking.resource", id), runAt, taskDeadline);
	}

	@Override
	public String taskType() {
		return TASK_TYPE;
	}

	@Override
	@Transactional
	public void handle(UUID taskId, JsonNode payload) {
		var kind = Kind.valueOf(payload.required("kind").stringValue());
		var id = UUID.fromString(payload.required("resourceId").stringValue());
		long cycle = payload.required("cycle").longValue();
		switch (Action.valueOf(payload.required("action").stringValue())) {
			case EXPIRE -> expire(kind, id, cycle);
			case REMIND -> remind(kind, id, cycle);
		}
	}

	private void expire(Kind kind, UUID id, long cycle) {
		var now = OffsetDateTime.now(clock);
		if (kind.publication) {
			publications.expire(PublicationKind.valueOf(kind.name()), id, cycle, now);
		} else {
			availabilities.expire(AvailabilityKind.valueOf(kind.name()), id, cycle, now);
		}
	}

	private void remind(Kind kind, UUID id, long cycle) {
		var reference = reminderTarget(kind, id, cycle, false);
		if (reference == null || !accounts.lockActivePlayersForUpdate(reference.ownerId(), reference.ownerId())
				.contains(reference.ownerId())) return;
		var target = reminderTarget(kind, id, cycle, true);
		var now = OffsetDateTime.now(clock);
		if (target != null && now.isBefore(target.expiresAt()) && !now.isBefore(target.expiresAt().minus(kind.reminderLead))) {
			events.publishEvent(new EncounterDeadlineReminder(id, target.ownerId(), kind.publication, cycle, now, target.expiresAt()));
		}
	}

	private ReminderTarget reminderTarget(Kind kind, UUID id, long cycle, boolean lock) {
		return jdbc.query("""
				select %1$s as owner_id, expires_at from buddyup.%2$s
				where id = ? and lifecycle_cycle = ? and status = ?
				""".formatted(kind.publication ? "owner_id" : "player_id", kind.table) + (lock ? "for update" : ""),
				(row, index) -> new ReminderTarget(row.getObject("owner_id", UUID.class),
						row.getObject("expires_at", OffsetDateTime.class)), id, cycle, kind.publication ? "OPEN" : "ACTIVE")
				.stream().findFirst().orElse(null);
	}

	enum Kind {
		SPOT_GROUP("spot_publication", true, Duration.ofMinutes(20), Duration.ofMinutes(5)),
		RECURRING_RECRUITMENT("recruitment_publication", true, Duration.ofDays(7), Duration.ofHours(24)),
		SPOT_PLAYER("spot_availability", false, Duration.ofMinutes(20), Duration.ofMinutes(5)),
		RECURRING_PLAYER("recruitment_availability", false, Duration.ofDays(7), Duration.ofHours(24));

		final String table;
		final boolean publication;
		final Duration duration;
		final Duration reminderLead;

		Kind(String table, boolean publication, Duration duration, Duration reminderLead) {
			this.table = table;
			this.publication = publication;
			this.duration = duration;
			this.reminderLead = reminderLead;
		}
	}

	private enum Action { REMIND, EXPIRE }
	private record ReminderTarget(UUID ownerId, OffsetDateTime expiresAt) {}
}
