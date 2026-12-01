package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class DiscoveryRepository {
	private static final String VISIBLE = """
			from buddyup.matchmaking_discovery_items item
			join buddyup.accounts_active_players player on player.id = item.player_id
			join buddyup.catalog_discovery_games game using (source_catalog, game_id)
			left join buddyup.catalog_discovery_modes mode using (source_catalog, game_id, mode_id)
			where item.player_id <> :viewer and item.expires_at > :now
			  and (item.mode_id is null or mode.public_id is not null)
			  and not exists (
			      select from buddyup.social_hidden_players hidden
			      where hidden.viewer_id = :viewer and hidden.player_id = item.player_id
			  )
			""";
	private final NamedParameterJdbcTemplate jdbc;

	DiscoveryRepository(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	List<DiscoveryItem> discover(UUID viewer, DiscoveryKind kind, UUID gameId, List<String> languages,
			MatchmakingCursor cursor, int fetch, OffsetDateTime now) {
		var parameters = new MapSqlParameterSource().addValue("viewer", viewer).addValue("now", now)
				.addValue("kind", kind.name()).addValue("fetch", fetch);
		String gameFilter = "";
		if (gameId != null) {
			gameFilter = """
					and (item.source_catalog, item.game_id) = (
					    select catalog.source_catalog, catalog.game_id
					    from buddyup.catalog_discovery_games catalog where catalog.public_id = :game
					)
					""";
			parameters.addValue("game", gameId);
		}
		String languageFilter = "";
		if (!languages.isEmpty()) {
			languageFilter = """
					and exists (
					    select from buddyup.accounts_player_languages language
					    where language.player_id = item.player_id and language.language_code in (:languages)
					)
					""";
			parameters.addValue("languages", languages);
		}
		String cursorFilter = "";
		if (cursor != null) {
			cursorFilter = "and (item.created_at, item.id) < (:cursorTime, :cursorId)\n";
			parameters.addValue("cursorTime", cursor.time()).addValue("cursorId", cursor.id());
		}
		return jdbc.query("""
				select item.id, item.kind, item.player_id, game.public_id as game_id,
				       mode.public_id as mode_id, item.created_at, item.expires_at
				""" + VISIBLE + "and item.kind = :kind\n" + gameFilter + languageFilter + cursorFilter + """
				order by item.created_at desc, item.id desc limit :fetch
				""", parameters, (row, index) -> new DiscoveryItem(row.getObject("id", UUID.class),
						DiscoveryKind.valueOf(row.getString("kind")), row.getObject("player_id", UUID.class),
						row.getObject("game_id", UUID.class), row.getObject("mode_id", UUID.class),
						row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class)));
	}

	List<HomeGameSummary> home(UUID viewer, OffsetDateTime now) {
		var parameters = new MapSqlParameterSource().addValue("viewer", viewer).addValue("now", now);
		return jdbc.query("""
				with own_games as (
				    select game.public_id, profile.source_catalog, profile.game_id
				    from buddyup.accounts_player_games profile
				    join buddyup.catalog_discovery_games game using (source_catalog, game_id)
				    where profile.player_id = :viewer
				), discovery_counts as (
				    select game.public_id,
				           count(*) filter (where item.kind = 'SPOT_GROUP') as spot_groups,
				           count(*) filter (where item.kind = 'SPOT_PLAYER') as spot_players,
				           count(*) filter (where item.kind = 'RECURRING_RECRUITMENT') as recurring_recruitments,
				           count(*) filter (where item.kind = 'RECURRING_PLAYER') as recurring_players
				""" + VISIBLE + """
				    and (item.source_catalog, item.game_id) in (select source_catalog, game_id from own_games)
				    group by game.public_id
				)
				select own.public_id, counts.spot_groups, counts.spot_players, counts.recurring_recruitments, counts.recurring_players
				from own_games own left join discovery_counts counts using (public_id)
				order by own.public_id
				""", parameters, (row, index) -> new HomeGameSummary(row.getObject("public_id", UUID.class), row.getLong("spot_groups"),
						row.getLong("spot_players"), row.getLong("recurring_recruitments"), row.getLong("recurring_players")));
	}

	boolean canView(UUID viewer, UUID player) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (select from buddyup.accounts_active_players active where active.id = :player)
				   and not exists (
				       select from buddyup.social_hidden_players hidden
				       where hidden.viewer_id = :viewer and hidden.player_id = :player
				   )
				""", new MapSqlParameterSource().addValue("viewer", viewer).addValue("player", player), Boolean.class));
	}
}
