package com.buddyup.api.accounts;

import java.time.OffsetDateTime;
import java.util.UUID;

public record PlayerGameRemoved(UUID playerId, String sourceCatalog, UUID gameId, OffsetDateTime occurredAt) {}
