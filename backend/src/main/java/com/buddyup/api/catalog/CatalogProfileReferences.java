package com.buddyup.api.catalog;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface CatalogProfileReferences {
	Optional<Game> game(UUID publicId);
	Map<UUID, Game> games(Set<UUID> publicIds);
	Optional<UUID> platform(Game game, UUID publicId);
	Optional<UUID> role(Game game, UUID publicId);
	Optional<Mode> mode(Game game, UUID publicId);
	Optional<UUID> rank(Mode mode, UUID publicId);
	Optional<UUID> map(Mode mode, UUID publicId);

	record Game(String sourceCatalog, UUID rawId) {}
	record Mode(Game game, UUID rawId, UUID rankSetId) {}
}
