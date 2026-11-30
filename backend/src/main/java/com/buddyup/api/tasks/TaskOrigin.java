package com.buddyup.api.tasks;

import java.util.UUID;

public record TaskOrigin(String type, UUID id) {
	public TaskOrigin {
		if (type == null || !type.matches("[a-z][a-z0-9._-]{0,99}") || id == null) {
			throw new IllegalArgumentException("Invalid task origin");
		}
	}
}
