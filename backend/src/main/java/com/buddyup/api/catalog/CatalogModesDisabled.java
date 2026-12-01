package com.buddyup.api.catalog;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record CatalogModesDisabled(List<ModeKey> modes, OffsetDateTime disabledAt) {
	public record ModeKey(String sourceCatalog, UUID gameId, UUID modeId) {}
}
