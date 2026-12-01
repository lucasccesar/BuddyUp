package com.buddyup.api.accounts;

import java.time.OffsetDateTime;
import java.util.UUID;

public record AccountSuspended(UUID playerId, OffsetDateTime occurredAt) {}
