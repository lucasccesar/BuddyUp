package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ConnectionAccepted(UUID interactionId, OffsetDateTime acceptedAt) {}
