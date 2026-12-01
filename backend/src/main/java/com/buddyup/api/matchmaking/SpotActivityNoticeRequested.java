package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record SpotActivityNoticeRequested(Kind kind, UUID recipientId, UUID interactionId, UUID publicationId,
		long publicationRevision, OffsetDateTime occurredAt, OffsetDateTime actionableUntil) {
	public enum Kind { PARTICIPANT_REMOVED, APPLICATION_RECONFIRMATION_REQUIRED }
}
