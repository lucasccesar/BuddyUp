package com.buddyup.api.matchmaking;

import java.util.Optional;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public interface ReportablePublications {
	Optional<Snapshot> findReportablePublication(UUID viewer, UUID publicationId);

	record Snapshot(long revision, JsonNode content) {}
}
