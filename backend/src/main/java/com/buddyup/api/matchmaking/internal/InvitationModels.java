package com.buddyup.api.matchmaking.internal;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;

enum InvitationKind {
	SPOT(AvailabilityKind.SPOT_PLAYER, PublicationKind.SPOT_GROUP, "SPOT_INVITATION", Duration.ofMinutes(30)),
	RECURRING(AvailabilityKind.RECURRING_PLAYER, PublicationKind.RECURRING_RECRUITMENT, "RECURRING_INVITATION",
			Duration.ofDays(3));

	final AvailabilityKind availabilityKind;
	final PublicationKind publicationKind;
	final String interactionKind;
	final Duration lifetime;

	InvitationKind(AvailabilityKind availabilityKind, PublicationKind publicationKind, String interactionKind, Duration lifetime) {
		this.availabilityKind = availabilityKind;
		this.publicationKind = publicationKind;
		this.interactionKind = interactionKind;
		this.lifetime = lifetime;
	}
}

record CreateInvitation(@NotNull InvitationKind kind, @NotNull UUID availabilityId, @NotNull UUID gameId,
		UUID publicationId, UUID positionId) {}

record Invitation(UUID id, InvitationKind kind, UUID availabilityId, UUID gameId, UUID inviterId, UUID recipientId, UUID publicationId,
		UUID positionId, InteractionStatus status, String closeReason, OffsetDateTime createdAt, OffsetDateTime expiresAt,
		OffsetDateTime acceptedAt, OffsetDateTime closedAt) {
	boolean includes(UUID player) {
		return inviterId.equals(player) || recipientId.equals(player);
	}

	InteractionView viewAt(OffsetDateTime now, PublicationRow publication) {
		var current = status;
		String reason = closeReason;
		var closed = status == InteractionStatus.CLOSED ? closedAt : null;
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
		return new InteractionView(id, kind.interactionKind, current, reason, gameId, publicationId, availabilityId, inviterId,
				recipientId, positionId == null ? List.of() : List.of(positionId), createdAt, expiresAt, acceptedAt, closed);
	}
}
