package com.buddyup.api.moderation;

import java.time.OffsetDateTime;
import java.util.UUID;

public record NoShowNoticeRequested(UUID recipientId, UUID caseId, Phase phase, OffsetDateTime occurredAt,
		OffsetDateTime actionableUntil) {
	public enum Phase { OPENED, DECIDED }
}
