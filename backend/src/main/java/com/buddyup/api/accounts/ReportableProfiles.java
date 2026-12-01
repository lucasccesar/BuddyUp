package com.buddyup.api.accounts;

import java.util.Optional;
import java.util.UUID;

public interface ReportableProfiles {
	Optional<Snapshot> findReportableProfile(UUID playerId);

	record Snapshot(UUID playerId, String name, String nickname, String bio, String avatarUrl) {}
}
