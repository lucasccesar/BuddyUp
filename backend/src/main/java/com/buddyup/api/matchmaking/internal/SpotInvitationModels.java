package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.NotNull;

enum InvitationKind { SPOT, RECURRING }

enum InvitationStatus { PENDING, ACCEPTED, DECLINED, CANCELLED, CLOSED, EXPIRED }

record CreateInvitation(@NotNull InvitationKind kind, @NotNull UUID availabilityId, @NotNull UUID gameId,
		UUID publicationId, UUID positionId) {}

record SpotInvitation(UUID id, UUID availabilityId, UUID gameId, UUID inviterId, UUID recipientId, UUID publicationId,
		UUID positionId, InvitationStatus status, String closeReason, OffsetDateTime createdAt, OffsetDateTime expiresAt,
		OffsetDateTime acceptedAt, OffsetDateTime closedAt) {
	boolean includes(UUID player) {
		return inviterId.equals(player) || recipientId.equals(player);
	}

	InvitationView viewAt(OffsetDateTime now, PublicationRow publication) {
		var current = status;
		String reason = closeReason;
		var closed = closedAt;
		if (status == InvitationStatus.PENDING) {
			if (publication != null && publication.expiresAt().isBefore(expiresAt)
					&& publication.effectiveAt(now).status() == PublicationStatus.EXPIRED) {
				current = InvitationStatus.CLOSED;
				reason = "PUBLICATION_CLOSED";
				closed = publication.expiresAt();
			} else if (!expiresAt.isAfter(now)) {
				current = InvitationStatus.EXPIRED;
			}
		}
		return new InvitationView(id, "SPOT_INVITATION", current, reason, gameId, publicationId, availabilityId, inviterId,
				recipientId, positionId == null ? List.of() : List.of(positionId), createdAt, expiresAt, acceptedAt, closed);
	}
}

record InvitationView(UUID id, String kind, InvitationStatus status, String closeReason, UUID gameId, UUID publicationId,
		UUID availabilityId, UUID initiatorId, UUID recipientId, List<UUID> positionIds, OffsetDateTime createdAt,
		OffsetDateTime expiresAt, OffsetDateTime acceptedAt, @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime closedAt) {}

record AcceptedInvitation(UUID id, InvitationStatus status) {}
