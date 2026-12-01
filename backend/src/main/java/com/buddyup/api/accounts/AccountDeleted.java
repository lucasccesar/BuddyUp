package com.buddyup.api.accounts;

import java.time.OffsetDateTime;
import java.util.UUID;

public record AccountDeleted(UUID playerId, OffsetDateTime occurredAt) {}
