package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record EncounterDeadlineReminder(UUID resourceId, UUID ownerId, boolean publication, long cycle,
		OffsetDateTime occurredAt, OffsetDateTime expiresAt) {}
