package com.buddyup.api.catalog.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class CatalogRepository {
    private final JdbcTemplate jdbc;

    CatalogRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void lockForPublication() {
        jdbc.query("select pg_advisory_xact_lock_shared(hashtext('buddyup:initial-catalog')::bigint)", row -> {});
    }

    CatalogPage<CatalogGame> games(int limit, CatalogCursor cursor) {
        String filter = cursor == null ? "" : "where (lower(name), id) > (?, ?::uuid)";
        String sql = """
                select id, name, slug, cover_url, summary, lower(name) as name_key
                from buddyup.catalog_active_games
                %s
                order by lower(name), id
                limit ?
                """.formatted(filter);
        List<GameRow> rows = cursor == null
                ? jdbc.query(sql, CatalogRepository::gameRow, limit + 1)
                : jdbc.query(sql, CatalogRepository::gameRow, cursor.nameKey(), cursor.id(), limit + 1);
        return page(rows, limit, row -> row.game(), row -> row.nameKey(), row -> row.game().id());
    }

    CatalogGame game(UUID id) {
        List<CatalogGame> games = jdbc.query("""
                select id, name, slug, cover_url, summary
                from buddyup.catalog_active_games where id = ?
                """, (rs, row) -> new CatalogGame(uuid(rs, "id"), rs.getString("name"), rs.getString("slug"),
                        rs.getString("cover_url"), rs.getString("summary")), id);
        return games.isEmpty() ? null : games.getFirst();
    }

    CatalogPage<CatalogMode> modes(UUID gameId, int limit, CatalogCursor cursor) {
        String filter = cursor == null ? "" : "and (lower(name), id) > (?, ?::uuid)";
        String sql = """
                select id, game_id, name, code, team_size, team_count, uses_roles, is_ranked,
                       lower(name) as name_key
                from buddyup.catalog_active_game_modes
                where game_id = ? %s
                order by lower(name), id
                limit ?
                """.formatted(filter);
        List<ModeRow> rows = cursor == null
                ? jdbc.query(sql, CatalogRepository::modeRow, gameId, limit + 1)
                : jdbc.query(sql, CatalogRepository::modeRow, gameId, cursor.nameKey(), cursor.id(), limit + 1);
        return page(rows, limit, row -> row.mode(), row -> row.nameKey(), row -> row.mode().id());
    }

    ModeKey mode(UUID id) {
        List<ModeKey> modes = jdbc.query("""
                select mode.source_catalog, mode.id as raw_id, mode.game_id as raw_game_id,
                       mode.rank_set_id, active.id, active.game_id, active.name, active.code,
                       active.team_size, active.team_count, active.uses_roles, active.is_ranked
                from buddyup.catalog_active_game_modes active
                join buddyup.catalog_game_modes mode
                  on active.id = md5(jsonb_build_array('game_modes', mode.source_catalog, mode.id)::text)::uuid
                where active.id = ?
                """, (rs, row) -> new ModeKey(rs.getString("source_catalog"), uuid(rs, "raw_id"),
                        uuid(rs, "raw_game_id"), uuid(rs, "rank_set_id"), mode(rs)), id);
        return modes.isEmpty() ? null : modes.getFirst();
    }

    CatalogModeDetails details(ModeKey key, LocalDate today) {
        return new CatalogModeDetails(key.mode(), platforms(key), ranks(key), roles(key), servers(key),
                crossplay(key), rules(key, today), partySizes(key));
    }

    private List<Integer> partySizes(ModeKey key) {
        return jdbc.query("""
                select party_size from buddyup.catalog_mode_party_sizes
                where source_catalog = ? and mode_id = ? order by party_size
                """, (rs, row) -> rs.getInt("party_size"), key.sourceCatalog(), key.rawId());
    }

    List<CatalogPlatform> platforms(ModeKey key) {
        return jdbc.query("""
                select md5(jsonb_build_array('platforms', platform.source_catalog, platform.id)::text)::uuid as id,
                       platform.name, platform.slug, platform.abbreviation,
                       case when not game_platform.is_enabled or mode_platform.is_available = false then 'UNAVAILABLE'
                            when mode_platform.mode_id is null then 'UNKNOWN'
                            else 'AVAILABLE' end as availability
                from buddyup.catalog_game_platforms game_platform
                join buddyup.catalog_platforms platform
                  on platform.source_catalog = game_platform.source_catalog
                 and platform.id = game_platform.platform_id
                left join buddyup.catalog_mode_platforms mode_platform
                  on mode_platform.source_catalog = game_platform.source_catalog
                 and mode_platform.game_id = game_platform.game_id
                 and mode_platform.platform_id = game_platform.platform_id
                 and mode_platform.mode_id = ?
                where game_platform.source_catalog = ? and game_platform.game_id = ?
                order by platform.name, platform.id
                """, (rs, row) -> new CatalogPlatform(uuid(rs, "id"), rs.getString("name"),
                        rs.getString("slug"), rs.getString("abbreviation"),
                        CatalogAvailability.valueOf(rs.getString("availability"))),
                key.rawId(), key.sourceCatalog(), key.rawGameId());
    }

    List<CatalogRank> ranks(ModeKey key) {
        if (key.rankSetId() == null) return List.of();
        return jdbc.query("""
                select md5(jsonb_build_array('ranks', rank.source_catalog, rank.id)::text)::uuid as id,
                       rank.code, rank.name, rank.division, rank.sort_order, rank.min_numeric_rating
                from buddyup.catalog_rank_sets rank_set
                join buddyup.catalog_ranks rank
                  on rank.source_catalog = rank_set.source_catalog and rank.rank_set_id = rank_set.id
                where rank_set.source_catalog = ? and rank_set.id = ?
                  and rank_set.is_active and rank.is_active
                order by rank.sort_order, rank.id
                """, (rs, row) -> new CatalogRank(uuid(rs, "id"), rs.getString("code"),
                        rs.getString("name"), rs.getString("division"), rs.getInt("sort_order"),
                        rs.getBigDecimal("min_numeric_rating")), key.sourceCatalog(), key.rankSetId());
    }

    List<CatalogRole> roles(ModeKey key) {
        return jdbc.query("""
                select md5(jsonb_build_array('game_roles', role.source_catalog, role.id)::text)::uuid as id,
                       role.code, role.name, role.description,
                       mode_role.min_slots_per_team, mode_role.max_slots_per_team
                from buddyup.catalog_mode_roles mode_role
                join buddyup.catalog_game_roles role
                  on role.source_catalog = mode_role.source_catalog and role.id = mode_role.role_id
                where mode_role.source_catalog = ? and mode_role.mode_id = ? and role.is_active
                order by role.name, role.id
                """, (rs, row) -> new CatalogRole(uuid(rs, "id"), rs.getString("code"),
                        rs.getString("name"), rs.getString("description"),
                        nullableInteger(rs, "min_slots_per_team"), nullableInteger(rs, "max_slots_per_team")),
                key.sourceCatalog(), key.rawId());
    }

    List<CatalogServer> servers(ModeKey key) {
        return jdbc.query("""
                select md5(jsonb_build_array('game_servers', server.source_catalog, server.id)::text)::uuid as id,
                       server.code, server.name, server.region_code, mode_server.is_available
                from buddyup.catalog_mode_servers mode_server
                join buddyup.catalog_game_servers server
                  on server.source_catalog = mode_server.source_catalog and server.id = mode_server.server_id
                where mode_server.source_catalog = ? and mode_server.mode_id = ? and server.is_active
                order by server.name, server.id
                """, (rs, row) -> new CatalogServer(uuid(rs, "id"), rs.getString("code"),
                        rs.getString("name"), rs.getString("region_code"), rs.getBoolean("is_available")),
                key.sourceCatalog(), key.rawId());
    }

    private List<CatalogCrossplay> crossplay(ModeKey key) {
        return jdbc.query("""
                select md5(jsonb_build_array('platforms', relation.source_catalog, relation.platform_a_id)::text)::uuid
                           as platform_a_id,
                       md5(jsonb_build_array('platforms', relation.source_catalog, relation.platform_b_id)::text)::uuid
                           as platform_b_id,
                       relation.is_compatible
                from buddyup.catalog_mode_crossplay relation
                where relation.source_catalog = ? and relation.mode_id = ?
                order by relation.platform_a_id, relation.platform_b_id
                """, (rs, row) -> new CatalogCrossplay(uuid(rs, "platform_a_id"),
                        uuid(rs, "platform_b_id"), rs.getBoolean("is_compatible")),
                key.sourceCatalog(), key.rawId());
    }

    private List<CatalogRule> rules(ModeKey key, LocalDate today) {
        return jdbc.query("""
                select rule_code, rule_value, validation_input
                from buddyup.catalog_mode_eligibility_rules
                where source_catalog = ? and mode_id = ? and is_active
                  and effective_from <= ? and (effective_to is null or effective_to >= ?)
                order by rule_code, id
                """, (rs, row) -> new CatalogRule(rs.getString("rule_code"), rs.getString("rule_value"),
                        rs.getString("validation_input")),
                key.sourceCatalog(), key.rawId(), today, today);
    }

    private static GameRow gameRow(ResultSet rs, int row) throws SQLException {
        return new GameRow(new CatalogGame(uuid(rs, "id"), rs.getString("name"), rs.getString("slug"),
                rs.getString("cover_url"), rs.getString("summary")), rs.getString("name_key"));
    }

    private static ModeRow modeRow(ResultSet rs, int row) throws SQLException {
        return new ModeRow(mode(rs), rs.getString("name_key"));
    }

    private static CatalogMode mode(ResultSet rs) throws SQLException {
        return new CatalogMode(uuid(rs, "id"), uuid(rs, "game_id"), rs.getString("name"),
                rs.getString("code"), nullableInteger(rs, "team_size"), nullableInteger(rs, "team_count"),
                rs.getBoolean("uses_roles"), rs.getBoolean("is_ranked"));
    }

    private static Integer nullableInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException {
        return (UUID) rs.getObject(column);
    }

    private static <R, T> CatalogPage<T> page(List<R> rows, int limit, java.util.function.Function<R, T> value,
            java.util.function.Function<R, String> nameKey, java.util.function.Function<R, UUID> id) {
        int count = Math.min(rows.size(), limit);
        List<T> items = new ArrayList<>(count);
        for (int index = 0; index < count; index++) items.add(value.apply(rows.get(index)));
        String nextCursor = rows.size() > limit
                ? new CatalogCursor(nameKey.apply(rows.get(count - 1)), id.apply(rows.get(count - 1))).encode()
                : null;
        return new CatalogPage<>(items, nextCursor);
    }

    private record GameRow(CatalogGame game, String nameKey) {}
    private record ModeRow(CatalogMode mode, String nameKey) {}
    record ModeKey(String sourceCatalog, UUID rawId, UUID rawGameId, UUID rankSetId, CatalogMode mode) {}
}
