package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;

enum InvitationKind { SPOT, RECURRING }

record CreateInvitation(@NotNull InvitationKind kind, @NotNull UUID availabilityId, @NotNull UUID gameId,
		UUID publicationId, UUID positionId) {}

record SpotInvitation(UUID id, UUID availabilityId, UUID gameId, UUID inviterId, UUID recipientId, UUID publicationId,
		UUID positionId, InteractionStatus status, String closeReason, OffsetDateTime createdAt, OffsetDateTime expiresAt,
		OffsetDateTime acceptedAt, OffsetDateTime closedAt) {
	boolean includes(UUID player) {
		return inviterId.equals(player) || recipientId.equals(player);
	}

	InteractionView viewAt(OffsetDateTime now, PublicationRow publication) {
		var current = status;
		String reason = closeReason;
		var closed = closedAt;
		if (status == InteractionStatus.PENDING) {
			if (publication != null && publication.expiresAt().isBefore(expiresAt)
					&& publication.effectiveAt(now).status() == PublicationStatus.EXPIRED) {
				current = InteractionStatus.CLOSED;
				reason = "PUBLICATION_CLOSED";
				closed = publication.expiresAt();
			} else if (!expiresAt.isAfter(now)) {
				current = InteractionStatus.EXPIRED;
			}
		}
		return new InteractionView(id, "SPOT_INVITATION", current, reason, gameId, publicationId, availabilityId, inviterId,
				recipientId, positionId == null ? List.of() : List.of(positionId), createdAt, expiresAt, acceptedAt, closed);
	}
}
