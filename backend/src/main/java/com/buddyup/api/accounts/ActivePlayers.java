package com.buddyup.api.accounts;

import java.util.Set;
import java.util.UUID;

public interface ActivePlayers {
	Set<UUID> lockActivePlayers(UUID first, UUID second);

	Set<UUID> lockActivePlayersForUpdate(UUID first, UUID second);
}
