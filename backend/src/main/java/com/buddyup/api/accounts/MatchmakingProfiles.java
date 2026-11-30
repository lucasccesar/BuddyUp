package com.buddyup.api.accounts;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public interface MatchmakingProfiles {
	GamePreferences gamePreferences(UUID playerId, UUID gameId, UUID modeId);
	Map<UUID, GamePreferences> gamePreferences(Set<UUID> playerIds, UUID gameId, UUID modeId);

	record GamePreferences(Set<UUID> platformIds, Set<UUID> roleIds, List<PlatformRank> ranks) {}

	record PlatformRank(UUID platformId, UUID rankId) {}
}
