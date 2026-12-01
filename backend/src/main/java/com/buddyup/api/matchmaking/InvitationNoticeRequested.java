package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record InvitationNoticeRequested(UUID recipientId, UUID interactionId, UUID publicationId,
		OffsetDateTime occurredAt, OffsetDateTime actionableUntil) {}
