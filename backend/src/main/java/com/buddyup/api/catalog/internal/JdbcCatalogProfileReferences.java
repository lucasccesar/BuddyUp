package com.buddyup.api.catalog.internal;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.catalog.CatalogProfileReferences;

@Repository
class JdbcCatalogProfileReferences implements CatalogProfileReferences {
	private final JdbcTemplate jdbc;

	JdbcCatalogProfileReferences(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<Game> game(UUID publicId) {
		return jdbc.query("""
				select source_catalog, id from buddyup.catalog_games
				where is_active and md5(jsonb_build_array('games', source_catalog, id)::text)::uuid = ?
				""", (row, number) -> new Game(row.getString(1), row.getObject(2, UUID.class)), publicId)
				.stream().findFirst();
	}

	@Override
	public Map<UUID, Game> games(Set<UUID> publicIds) {
		return jdbc.query("""
				select id, source_catalog, md5(jsonb_build_array('games', source_catalog, id)::text)::uuid as public_id
				from buddyup.catalog_games where is_active
				and md5(jsonb_build_array('games', source_catalog, id)::text)::uuid = any(?)
				""", statement -> statement.setArray(1, statement.getConnection().createArrayOf("uuid", publicIds.toArray())), row -> {
			var games = new HashMap<UUID, Game>();
			while (row.next()) {
				games.put(row.getObject("public_id", UUID.class),
						new Game(row.getString("source_catalog"), row.getObject("id", UUID.class)));
			}
			return games;
		});
	}

	@Override
	public Optional<UUID> platform(Game game, UUID publicId) {
		return jdbc.query("""
				select link.platform_id from buddyup.catalog_game_platforms link
				where link.source_catalog = ? and link.game_id = ? and link.is_enabled
				and md5(jsonb_build_array('platforms', link.source_catalog, link.platform_id)::text)::uuid = ?
				""", (row, number) -> row.getObject(1, UUID.class), game.sourceCatalog(), game.rawId(), publicId)
				.stream().findFirst();
	}

	@Override
	public Optional<UUID> role(Game game, UUID publicId) {
		return jdbc.query("""
				select role.id from buddyup.catalog_game_roles role
				where role.source_catalog = ? and role.game_id = ? and role.is_active
				and md5(jsonb_build_array('game_roles', role.source_catalog, role.id)::text)::uuid = ?
				""", (row, number) -> row.getObject(1, UUID.class), game.sourceCatalog(), game.rawId(), publicId)
				.stream().findFirst();
	}

	@Override
	public Optional<Mode> mode(Game game, UUID publicId) {
		return jdbc.query("""
				select mode.id, mode.rank_set_id from buddyup.catalog_game_modes mode
				where mode.source_catalog = ? and mode.game_id = ? and mode.is_active
				and md5(jsonb_build_array('game_modes', mode.source_catalog, mode.id)::text)::uuid = ?
				""", (row, number) -> new Mode(game, row.getObject(1, UUID.class), row.getObject(2, UUID.class)),
				game.sourceCatalog(), game.rawId(), publicId).stream().findFirst();
	}

	@Override
	public Optional<UUID> rank(Mode mode, UUID publicId) {
		if (mode.rankSetId() == null) return Optional.empty();
		return jdbc.query("""
				select rank.id from buddyup.catalog_ranks rank
				join buddyup.catalog_rank_sets ranks
				  on ranks.source_catalog = rank.source_catalog and ranks.id = rank.rank_set_id
				where rank.source_catalog = ? and rank.rank_set_id = ? and ranks.is_active and rank.is_active
				and md5(jsonb_build_array('ranks', rank.source_catalog, rank.id)::text)::uuid = ?
				""", (row, number) -> row.getObject(1, UUID.class), mode.game().sourceCatalog(), mode.rankSetId(), publicId)
				.stream().findFirst();
	}

	@Override
	public Optional<UUID> map(Mode mode, UUID publicId) {
		return jdbc.query("""
				select map.id from buddyup.catalog_mode_maps link
				join buddyup.catalog_game_maps map
				  on map.source_catalog = link.source_catalog and map.id = link.map_id
				where link.source_catalog = ? and link.game_id = ? and link.mode_id = ?
				and link.is_active and map.is_active
				and md5(jsonb_build_array('game_maps', map.source_catalog, map.id)::text)::uuid = ?
				""", (row, number) -> row.getObject(1, UUID.class), mode.game().sourceCatalog(),
				mode.game().rawId(), mode.rawId(), publicId).stream().findFirst();
	}
}
