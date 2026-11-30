package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

enum AvailabilityKind { SPOT_PLAYER, RECURRING_PLAYER }

enum AvailabilityStatus { ACTIVE, CLOSED, EXPIRED }

record CreateAvailability(@NotNull AvailabilityKind kind, @NotEmpty List<@NotNull UUID> gameIds) {}

record AvailabilityBatch(List<SpotAvailability> items) {}

record SpotAvailability(UUID id, AvailabilityKind kind, UUID playerId, UUID gameId, AvailabilityStatus status,
		String closeReason, long revision, OffsetDateTime createdAt, OffsetDateTime expiresAt) {
	SpotAvailability effectiveAt(OffsetDateTime now) {
		if (status == AvailabilityStatus.ACTIVE && !expiresAt.isAfter(now)) {
			return new SpotAvailability(id, kind, playerId, gameId, AvailabilityStatus.EXPIRED, null, revision + 1,
					createdAt, expiresAt);
		}
		return this;
	}
}
