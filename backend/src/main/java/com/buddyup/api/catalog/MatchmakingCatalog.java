package com.buddyup.api.catalog;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

public interface MatchmakingCatalog {
	Mode activeMode(UUID gameId, UUID modeId);

	void lockForPublication();

	record Mode(String sourceCatalog, UUID rawGameId, UUID rawModeId, Integer teamSize, boolean usesRoles,
			Map<UUID, Role> roles, Set<UUID> platformIds, Set<UUID> rankIds, Set<UUID> serverIds) {}

	record Role(Integer maxSlotsPerTeam) {}
}
