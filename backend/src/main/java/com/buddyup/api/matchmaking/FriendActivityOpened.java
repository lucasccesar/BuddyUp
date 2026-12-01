package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record FriendActivityOpened(UUID ownerId, UUID publicationId, UUID availabilityId,
		OffsetDateTime occurredAt, OffsetDateTime expiresAt) {}
