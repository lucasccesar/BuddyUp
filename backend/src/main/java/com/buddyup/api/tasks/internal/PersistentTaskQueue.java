package com.buddyup.api.tasks.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.tasks.TaskQueue;
import com.buddyup.api.tasks.TaskOrigin;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class PersistentTaskQueue implements TaskQueue {
	private final TaskQueueRepository repository;
	private final ObjectMapper json;
	private final Clock clock;

	PersistentTaskQueue(TaskQueueRepository repository, ObjectMapper json, Clock clock) {
		this.repository = repository;
		this.json = json;
		this.clock = clock;
	}

	@Override
	@Transactional
	public UUID enqueue(String taskType, String deduplicationKey, JsonNode payload, TaskOrigin origin,
			OffsetDateTime expiresAt) {
		return enqueueAt(taskType, deduplicationKey, payload, origin, OffsetDateTime.now(clock), expiresAt);
	}

	@Override
	@Transactional
	public UUID enqueueAt(String taskType, String deduplicationKey, JsonNode payload, TaskOrigin origin,
			OffsetDateTime availableAt, OffsetDateTime expiresAt) {
		var now = OffsetDateTime.now(clock);
		if (taskType == null || !taskType.matches("[a-z][a-z0-9._-]{0,99}")
				|| deduplicationKey == null || deduplicationKey.isBlank() || deduplicationKey.length() > 200
				|| payload == null || !payload.isObject() || expiresAt == null || availableAt == null
				|| !expiresAt.isAfter(now) || !expiresAt.isAfter(availableAt)) {
			throw new IllegalArgumentException("Invalid task");
		}
		return repository.enqueue(taskType, deduplicationKey, json.writeValueAsString(payload), origin, expiresAt,
				availableAt.isAfter(now) ? availableAt : now, now);
	}
}
