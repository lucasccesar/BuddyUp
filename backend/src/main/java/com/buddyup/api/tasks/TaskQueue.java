package com.buddyup.api.tasks;

import java.time.OffsetDateTime;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public interface TaskQueue {
	UUID enqueue(String taskType, String deduplicationKey, JsonNode payload, TaskOrigin origin,
			OffsetDateTime expiresAt);

	UUID enqueueAt(String taskType, String deduplicationKey, JsonNode payload, TaskOrigin origin,
			OffsetDateTime availableAt, OffsetDateTime expiresAt);
}
