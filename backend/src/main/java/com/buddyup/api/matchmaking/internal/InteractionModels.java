package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

enum InteractionStatus { PENDING, ACCEPTED, DECLINED, CANCELLED, CLOSED, EXPIRED, RECONFIRMATION_REQUIRED }

record InteractionView(UUID id, String kind, InteractionStatus status, String closeReason, UUID gameId, UUID publicationId,
		UUID availabilityId, UUID initiatorId, UUID recipientId, List<UUID> positionIds, OffsetDateTime createdAt,
		OffsetDateTime expiresAt, OffsetDateTime acceptedAt, @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime closedAt) {
	InteractionView {
		if ("PLAYER_BLOCKED".equals(closeReason)) closeReason = null;
	}
}

record AcceptedInteraction(UUID id, InteractionStatus status,
		@JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> warnings) {}

record DepartureOutcome(InteractionView interaction, PublicationView publication) {}
