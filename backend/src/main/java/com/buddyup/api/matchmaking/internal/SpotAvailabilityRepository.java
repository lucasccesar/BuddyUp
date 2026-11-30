package com.buddyup.api.matchmaking.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.catalog.CatalogProfileReferences.Game;

@Repository
class SpotAvailabilityRepository {
	private static final String SELECT_AVAILABILITY = """
			select id, player_id, md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid as game_id,
			       status, close_reason, revision, created_at, expires_at
			from buddyup.spot_availability
			""";
	private final JdbcTemplate jdbc;

	SpotAvailabilityRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	SpotAvailability find(UUID id) {
		return jdbc.query(SELECT_AVAILABILITY + "where id = ?", SpotAvailabilityRepository::row, id)
				.stream().findFirst().orElse(null);
	}

	List<SpotAvailability> listOwn(UUID player, OffsetDateTime since) {
		return jdbc.query(SELECT_AVAILABILITY + """
				where player_id = ? and coalesce(closed_at, expires_at) > ?
				order by coalesce(closed_at, expires_at) desc, id desc
				""", SpotAvailabilityRepository::row, player, since);
	}

	void expirePrevious(UUID player, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_availability set status = 'EXPIRED', revision = revision + 1
				where player_id = ? and status = 'ACTIVE' and expires_at <= ?
				""", player, now);
	}

	boolean insert(List<SpotAvailability> items, Map<UUID, Game> games) {
		var entries = items.stream().map(item -> {
			var game = games.get(item.gameId());
			return new Object[] {item.id(), item.playerId(), game.sourceCatalog(), game.rawId(), item.createdAt(), item.expiresAt()};
		}).toList();
		var writes = jdbc.batchUpdate("""
				insert into buddyup.spot_availability
				    (id, player_id, source_catalog, game_id, status, revision, created_at, expires_at)
				values (?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
				on conflict (player_id, source_catalog, game_id) where status = 'ACTIVE' do nothing
				""", entries);
		return Arrays.stream(writes).noneMatch(count -> count == 0);
	}

	void cancel(UUID id, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_availability
				set status = 'CLOSED', close_reason = 'PLAYER_CANCELLED', closed_at = ?, revision = revision + 1
				where id = ?
				""", now, id);
	}

	void closeOnAcceptance(UUID player, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_availability
				set status = 'CLOSED', close_reason = 'INVITATION_ACCEPTED', closed_at = ?, revision = revision + 1
				where player_id = ? and status = 'ACTIVE' and expires_at > ?
				""", now, player, now);
	}

	private static SpotAvailability row(ResultSet row, int index) throws SQLException {
		return new SpotAvailability(row.getObject("id", UUID.class), AvailabilityKind.SPOT_PLAYER,
				row.getObject("player_id", UUID.class), row.getObject("game_id", UUID.class),
				AvailabilityStatus.valueOf(row.getString("status")), row.getString("close_reason"), row.getLong("revision"),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class));
	}
}
