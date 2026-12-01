package com.buddyup.api.social;

import java.time.OffsetDateTime;
import java.util.UUID;

public record PlayerBlocked(UUID blockerId, UUID blockedId, OffsetDateTime occurredAt) {}
