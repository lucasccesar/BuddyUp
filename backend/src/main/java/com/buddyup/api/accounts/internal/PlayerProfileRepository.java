package com.buddyup.api.accounts.internal;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.catalog.CatalogProfileReferences.Game;

@Repository
class PlayerProfileRepository {
	private final JdbcTemplate jdbc;

	PlayerProfileRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	boolean lockActiveAccount(UUID playerId) {
		return !jdbc.query("select id from buddyup.account where id = ? and state = 'ACTIVE' for update",
				(row, number) -> row.getObject(1, UUID.class), playerId).isEmpty();
	}

	PlayerProfileView profile(UUID playerId) {
		var profiles = jdbc.query("""
				select p.account_id, p.display_name, p.nickname, p.country_or_region_code, p.bio,
		       p.avatar_url
				from buddyup.player_profile p join buddyup.account a on a.id = p.account_id
				where p.account_id = ? and a.state = 'ACTIVE'
				""", (row, number) -> new ProfileRow(row.getObject("account_id", UUID.class),
				row.getString("display_name"), row.getString("nickname"),
				row.getString("country_or_region_code"), row.getString("bio"),
				row.getString("avatar_url")), playerId);
		if (profiles.isEmpty()) return null;
		var profile = profiles.getFirst();
		List<String> languages = jdbc.query("""
				select language_code from buddyup.profile_language where profile_id = ? order by language_code
				""", (row, number) -> row.getString(1), playerId);
		List<PlayerGameProfileView> games = jdbc.query("""
				select id, source_catalog, game_id, created_at, updated_at
				from buddyup.player_game_profile where account_id = ? order by created_at, id
				""", (row, number) -> game(new GameRow(row.getObject("id", UUID.class),
				row.getString("source_catalog"), row.getObject("game_id", UUID.class),
				row.getObject("created_at", OffsetDateTime.class),
				row.getObject("updated_at", OffsetDateTime.class))), playerId);
		return new PlayerProfileView(profile.playerId(), profile.name(), profile.nickname(), profile.region(),
				languages, profile.bio(), profile.avatarUrl(), games);
	}

	PlayerGameProfileView game(UUID playerId, UUID publicGameId) {
		var profiles = jdbc.query("""
				select id, source_catalog, game_id, created_at, updated_at
				from buddyup.player_game_profile
				where account_id = ? and md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid = ?
				""", (row, number) -> new GameRow(row.getObject("id", UUID.class), row.getString("source_catalog"),
				row.getObject("game_id", UUID.class), row.getObject("created_at", OffsetDateTime.class),
				row.getObject("updated_at", OffsetDateTime.class)), playerId, publicGameId);
		return profiles.isEmpty() ? null : game(profiles.getFirst());
	}

	private PlayerGameProfileView game(GameRow profile) {
		UUID publicGameId = publicId("games", profile.source(), profile.gameId());
		List<PlayerPlatformView> platforms = jdbc.query("""
				select md5(jsonb_build_array('platforms', source_catalog, platform_id)::text)::uuid as public_id,
				       game_identifier, stats_url, is_primary
				from buddyup.player_game_platform where profile_id = ? order by is_primary desc, platform_id
				""", (row, number) -> new PlayerPlatformView(row.getObject("public_id", UUID.class),
				row.getString("game_identifier"), row.getString("stats_url"), row.getBoolean("is_primary")), profile.id());
		List<UUID> roles = jdbc.query("""
				select md5(jsonb_build_array('game_roles', source_catalog, role_id)::text)::uuid
				from buddyup.player_game_role where profile_id = ? order by role_id
				""", (row, number) -> row.getObject(1, UUID.class), profile.id());
		List<PlayerMetricView> metrics = jdbc.query("""
				select md5(jsonb_build_array('game_modes', source_catalog, mode_id)::text)::uuid as public_mode_id,
				       md5(jsonb_build_array('platforms', source_catalog, platform_id)::text)::uuid as public_platform_id,
				       context_code, metric_type,
				       case when rank_id is null then null
				            else md5(jsonb_build_array('ranks', source_catalog, rank_id)::text)::uuid end as public_rank_id,
				       numeric_value,
				       case when map_id is null then null
				            else md5(jsonb_build_array('game_maps', source_catalog, map_id)::text)::uuid end as public_map_id,
				       updated_at
				from buddyup.player_mode_metric where profile_id = ?
				order by mode_id, platform_id, context_code, metric_type, map_id
				""", (row, number) -> new PlayerMetricView(row.getObject("public_mode_id", UUID.class),
				row.getObject("public_platform_id", UUID.class), row.getString("context_code"),
				row.getString("metric_type"), row.getObject("public_rank_id", UUID.class),
				row.getBigDecimal("numeric_value"), row.getObject("public_map_id", UUID.class),
				row.getObject("updated_at", OffsetDateTime.class)), profile.id());
		return new PlayerGameProfileView(publicGameId, platforms, roles, metrics, profile.createdAt(), profile.updatedAt());
	}

	void updateProfile(UUID playerId, String name, String nickname, String nicknameKey, String region,
			String bio, String avatarUrl, List<String> languages) {
		jdbc.update("""
				update buddyup.player_profile
				set display_name = ?, nickname = ?, nickname_key = ?, country_or_region_code = ?, bio = ?,
				    avatar_url = ?
				where account_id = ?
				""", name, nickname, nicknameKey, region, bio, avatarUrl, playerId);
		jdbc.update("delete from buddyup.profile_language where profile_id = ?", playerId);
		for (String language : languages) {
			jdbc.update("insert into buddyup.profile_language (profile_id, language_code) values (?, ?)",
					playerId, language);
		}
	}

	UUID existingGame(UUID playerId, Game game) {
		var ids = jdbc.query("""
				select id from buddyup.player_game_profile
				where account_id = ? and source_catalog = ? and game_id = ? for update
				""", (row, number) -> row.getObject(1, UUID.class), playerId, game.sourceCatalog(), game.rawId());
		return ids.isEmpty() ? null : ids.getFirst();
	}

	UUID existingGame(UUID playerId, UUID publicGameId) {
		var ids = jdbc.query("""
				select id from buddyup.player_game_profile
				where account_id = ?
				and md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid = ?
				for update
				""", (row, number) -> row.getObject(1, UUID.class), playerId, publicGameId);
		return ids.isEmpty() ? null : ids.getFirst();
	}

	void createGame(UUID id, UUID playerId, Game game, OffsetDateTime now) {
		jdbc.update("""
				insert into buddyup.player_game_profile
				(id, account_id, source_catalog, game_id, created_at, updated_at) values (?, ?, ?, ?, ?, ?)
				""", id, playerId, game.sourceCatalog(), game.rawId(), now, now);
	}

	void clearGame(UUID id) {
		jdbc.update("delete from buddyup.player_mode_metric where profile_id = ?", id);
		jdbc.update("delete from buddyup.player_game_role where profile_id = ?", id);
		jdbc.update("delete from buddyup.player_game_platform where profile_id = ?", id);
	}

	void addPlatform(UUID profileId, Game game, UUID platformId, String identifier, String statsUrl,
			boolean primary) {
		jdbc.update("""
				insert into buddyup.player_game_platform
				(profile_id, source_catalog, game_id, platform_id, game_identifier, stats_url, is_primary)
				values (?, ?, ?, ?, ?, ?, ?)
				""", profileId, game.sourceCatalog(), game.rawId(), platformId, identifier, statsUrl, primary);
	}

	void addRole(UUID profileId, Game game, UUID roleId) {
		jdbc.update("""
				insert into buddyup.player_game_role (profile_id, source_catalog, game_id, role_id)
				values (?, ?, ?, ?)
				""", profileId, game.sourceCatalog(), game.rawId(), roleId);
	}

	void addMetric(UUID profileId, Game game, UUID modeId, UUID platformId, String contextCode,
			String metricType, UUID rankId, BigDecimal numericValue, UUID mapId, OffsetDateTime now) {
		jdbc.update("""
				insert into buddyup.player_mode_metric
				(id, profile_id, source_catalog, game_id, mode_id, platform_id, context_code, metric_type,
				 rank_id, numeric_value, map_id, updated_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", UUID.randomUUID(), profileId, game.sourceCatalog(), game.rawId(), modeId, platformId,
				contextCode, metricType, rankId, numericValue, mapId, now);
	}

	void touchGame(UUID profileId, OffsetDateTime now) {
		jdbc.update("update buddyup.player_game_profile set updated_at = ? where id = ?", now, profileId);
	}

	void deleteGame(UUID profileId) {
		jdbc.update("delete from buddyup.player_game_profile where id = ?", profileId);
	}

	private UUID publicId(String type, String source, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?, ?, ?)::text)::uuid", UUID.class,
				type, source, rawId);
	}

	private record ProfileRow(UUID playerId, String name, String nickname, String region,
			String bio, String avatarUrl) {}
	private record GameRow(UUID id, String source, UUID gameId, OffsetDateTime createdAt,
			OffsetDateTime updatedAt) {}
}
