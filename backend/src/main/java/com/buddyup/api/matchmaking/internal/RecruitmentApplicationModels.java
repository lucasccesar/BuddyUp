package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

record ApplicationRequest(@NotEmpty List<@NotNull UUID> positionIds) {}

record RecruitmentApplication(UUID id, UUID publicationId, UUID applicantId, List<UUID> positionIds,
		InteractionStatus status, String closeReason, OffsetDateTime createdAt, OffsetDateTime expiresAt,
		OffsetDateTime acceptedAt, OffsetDateTime closedAt) {
	InteractionView viewAt(PublicationRow publication, OffsetDateTime now) {
		var current = status == InteractionStatus.PENDING && !expiresAt.isAfter(now) ? InteractionStatus.EXPIRED : status;
		return new InteractionView(id, "RECURRING_APPLICATION", current, closeReason, publication.gameId(), publicationId,
				null, applicantId, publication.ownerId(), positionIds, createdAt, expiresAt, acceptedAt,
				current == InteractionStatus.CLOSED ? closedAt : null);
	}
}
