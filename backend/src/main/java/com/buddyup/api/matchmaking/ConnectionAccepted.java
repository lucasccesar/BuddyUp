package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ConnectionAccepted(UUID interactionId, OffsetDateTime acceptedAt, Area area, UUID initiatorId,
		UUID recipientId, FilledVacancy filledVacancy) {
	public enum Area { SPOT_GROUP, SPOT_PLAYER, RECURRING_RECRUITMENT, RECURRING_PLAYER }

	public record FilledVacancy(UUID positionId, int slotNumber) {}
}
