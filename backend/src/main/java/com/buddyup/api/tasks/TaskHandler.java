package com.buddyup.api.tasks;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

public interface TaskHandler {
	String taskType();

	void handle(UUID taskId, JsonNode payload) throws Exception;
}
