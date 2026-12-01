package com.buddyup.api.accounts.internal;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.accounts.MatchmakingProfiles.GamePreferences;
import com.buddyup.api.accounts.MatchmakingProfiles.PlatformRank;
import com.buddyup.api.accounts.ReportableProfiles;
import com.buddyup.api.catalog.CatalogProfileReferences.Game;

@Repository
class PlayerProfileRepository implements ReportableProfiles {
	private final JdbcTemplate jdbc;

	PlayerProfileRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	boolean lockActiveAccount(UUID playerId) {
		return !jdbc.query("select id from buddyup.account where id = ? and state = 'ACTIVE' for update",
				(row, number) -> row.getObject(1, UUID.class), playerId).isEmpty();
	}

	PlayerProfileView profile(UUID playerId) {
		return profile(playerId, false, null);
	}

	PlayerProfileView profile(UUID playerId, boolean requireVisible, UUID viewer) {
		var profile = profileRow(playerId, requireVisible, viewer).orElse(null);
		if (profile == null) return null;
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

	@Override
	public Optional<Snapshot> findReportableProfile(UUID playerId) {
		return profileRow(playerId, true, null)
				.map(profile -> new Snapshot(profile.playerId(), profile.name(), profile.nickname(), profile.bio(), profile.avatarUrl()));
	}

	private Optional<ProfileRow> profileRow(UUID playerId, boolean requireVisible, UUID viewer) {
		return jdbc.query("""
				select p.account_id, p.display_name, p.nickname, p.country_or_region_code, p.bio, p.avatar_url
				from buddyup.player_profile p join buddyup.account a on a.id = p.account_id
				where p.account_id = ? and a.state = 'ACTIVE' and (not ? or p.moderation_hidden_at is null)
				  and not exists (
				      select from buddyup.social_hidden_players where viewer_id = ? and player_id = p.account_id
				  )
				""", (row, number) -> new ProfileRow(row.getObject("account_id", UUID.class),
				row.getString("display_name"), row.getString("nickname"),
				row.getString("country_or_region_code"), row.getString("bio"),
				row.getString("avatar_url")), playerId, requireVisible, viewer).stream().findFirst();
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

	Map<UUID, GamePreferences> gamePreferences(Set<UUID> playerIds, UUID gameId, UUID modeId) {
		if (playerIds.isEmpty()) return Map.of();
		return jdbc.query("""
				select profile.account_id, ranks.platform_id, ranks.rank_id,
				    array(select md5(jsonb_build_array('platforms', p.source_catalog, p.platform_id)::text)::uuid
				          from buddyup.player_game_platform p where p.profile_id = profile.id) as platforms,
				    array(select md5(jsonb_build_array('game_roles', r.source_catalog, r.role_id)::text)::uuid
				          from buddyup.player_game_role r where r.profile_id = profile.id) as roles
				from buddyup.player_game_profile profile
				left join lateral (
				    select distinct md5(jsonb_build_array('platforms', m.source_catalog, m.platform_id)::text)::uuid as platform_id,
				           md5(jsonb_build_array('ranks', m.source_catalog, m.rank_id)::text)::uuid as rank_id
				    from buddyup.player_mode_metric m where m.profile_id = profile.id and m.rank_id is not null
				      and md5(jsonb_build_array('game_modes', m.source_catalog, m.mode_id)::text)::uuid = ?
				) ranks on true
				where profile.account_id = any(?)
				  and md5(jsonb_build_array('games', profile.source_catalog, profile.game_id)::text)::uuid = ?
				""", statement -> {
			statement.setObject(1, modeId);
			statement.setArray(2, statement.getConnection().createArrayOf("uuid", playerIds.toArray()));
			statement.setObject(3, gameId);
		}, rows -> {
			var result = new HashMap<UUID, GamePreferences>();
			while (rows.next()) {
				UUID player = rows.getObject("account_id", UUID.class);
				var preferences = result.get(player);
				if (preferences == null) {
					preferences = new GamePreferences(Set.of((UUID[]) rows.getArray("platforms").getArray()),
							Set.of((UUID[]) rows.getArray("roles").getArray()), new ArrayList<>());
					result.put(player, preferences);
				}
				UUID rank = rows.getObject("rank_id", UUID.class);
				if (rank != null) preferences.ranks().add(new PlatformRank(rows.getObject("platform_id", UUID.class), rank));
			}
			result.replaceAll((player, preferences) ->
					new GamePreferences(preferences.platformIds(), preferences.roleIds(), List.copyOf(preferences.ranks())));
			return result;
		});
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

	Game deleteGame(UUID playerId, UUID publicGameId) {
		return jdbc.query("""
				delete from buddyup.player_game_profile where account_id = ?
				and md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid = ?
				returning source_catalog, game_id
				""", (row, index) -> new Game(row.getString("source_catalog"), row.getObject("game_id", UUID.class)),
				playerId, publicGameId).stream().findFirst().orElse(null);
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
