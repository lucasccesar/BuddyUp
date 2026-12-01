package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

enum PublicationKind { SPOT_GROUP, RECURRING_RECRUITMENT }

enum PublicationStatus { OPEN, FULL, CLOSED, EXPIRED }

enum PublicationVisibility { VISIBLE, HIDDEN, REMOVED }

record CreatePublication(@NotNull PublicationKind kind, @NotNull UUID gameId, @NotNull UUID modeId,
		@NotEmpty List<@NotNull @Valid PositionInput> positions) {}

record UpdatePublication(@NotNull @Positive Long revision, @NotEmpty List<@NotNull @Valid PositionInput> positions) {}

record PositionInput(UUID roleId, @NotNull @Positive Integer quantity, @Valid PositionRequirements requirements) {}

@JsonInclude(JsonInclude.Include.NON_EMPTY)
record PositionRequirements(List<@NotNull UUID> platformIds, List<@NotNull UUID> rankIds,
		List<@NotNull UUID> serverIds, Boolean microphoneRequired) {
	PositionRequirements {
		platformIds = sorted(platformIds);
		rankIds = sorted(rankIds);
		serverIds = sorted(serverIds);
	}

	private static List<UUID> sorted(List<UUID> values) {
		return values == null ? List.of() : values.stream().sorted().toList();
	}
}

record PublicationRow(UUID id, PublicationKind kind, UUID ownerId, UUID gameId, UUID modeId, PublicationStatus status, String closeReason,
		long revision, OffsetDateTime createdAt, OffsetDateTime expiresAt, PublicationVisibility visibility) {
	PublicationRow effectiveAt(OffsetDateTime now) {
		if (status == PublicationStatus.OPEN && !now.isBefore(expiresAt)) {
			return new PublicationRow(id, kind, ownerId, gameId, modeId, PublicationStatus.EXPIRED, null,
					revision + 1, createdAt, expiresAt, visibility);
		}
		return this;
	}
}

record PublicationPositionRow(UUID id, UUID roleId, int quantity, int occupied, PositionRequirements requirements) {
	int open() {
		return quantity - occupied;
	}
}

record PendingApplication(UUID id, UUID applicantId, Set<UUID> positionIds) {}

record PublicationView(UUID id, PublicationKind kind, UUID ownerId, UUID gameId, UUID modeId, PublicationStatus status,
		String closeReason, List<PublicationPositionView> positions, long revision, OffsetDateTime createdAt,
		OffsetDateTime expiresAt) {
	static PublicationView from(PublicationRow publication, List<PublicationPositionRow> positions) {
		boolean open = publication.status() == PublicationStatus.OPEN;
		String reason = "ACCOUNT_SUSPENDED".equals(publication.closeReason()) ? null : publication.closeReason();
		return new PublicationView(publication.id(), publication.kind(), publication.ownerId(),
				publication.gameId(), publication.modeId(), publication.status(), reason,
				positions.stream().map(position -> new PublicationPositionView(position.id(), position.roleId(),
						position.quantity(), open ? position.open() : 0, position.requirements())).toList(),
				publication.revision(), publication.createdAt(), publication.expiresAt());
	}
}

record PublicationPositionView(UUID id, UUID roleId, int quantity, int open, PositionRequirements requirements) {}
