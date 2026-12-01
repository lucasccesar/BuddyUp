package com.buddyup.api.catalog;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public interface CatalogAdministration {
	BatchPage listBatches(String cursor, int limit);

	BatchDetails getBatch(UUID batchId);

	void lockForChange();

	BatchDetails applyBatch(UUID batchId, UUID actor, String reason);

	void deactivateMode(UUID modeId, UUID actor, String reason);

	record Batch(UUID id, String filename, String sha256, String status, OffsetDateTime createdAt,
			OffsetDateTime appliedAt, UUID appliedBy, String reason) {}

	record BatchDetails(Batch batch, JsonNode sources, JsonNode preview, JsonNode errors) {}

	record BatchPage(List<Batch> items, String nextCursor) {}
}
