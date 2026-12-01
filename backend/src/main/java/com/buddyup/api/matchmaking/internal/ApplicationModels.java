package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

record ApplicationRequest(@NotEmpty List<@NotNull UUID> positionIds) {}

record Application(UUID id, PublicationKind kind, UUID publicationId, UUID applicantId, List<UUID> positionIds,
		InteractionStatus status, String closeReason, OffsetDateTime createdAt, OffsetDateTime expiresAt,
		UUID acceptedPositionId, OffsetDateTime acceptedAt, OffsetDateTime closedAt) {
	InteractionView viewAt(PublicationRow publication, OffsetDateTime now) {
		var deadline = expiresAt == null ? publication.expiresAt() : expiresAt;
		boolean waiting = status == InteractionStatus.PENDING || status == InteractionStatus.RECONFIRMATION_REQUIRED;
		var current = waiting && !deadline.isAfter(now) ? InteractionStatus.EXPIRED : status;
		var interactionKind = kind == PublicationKind.SPOT_GROUP ? "SPOT_APPLICATION" : "RECURRING_APPLICATION";
		return new InteractionView(id, interactionKind, current, closeReason, publication.gameId(), publicationId,
				null, applicantId, publication.ownerId(), positionIds, createdAt, deadline, acceptedAt,
				current == InteractionStatus.CLOSED ? closedAt : null);
	}
}
