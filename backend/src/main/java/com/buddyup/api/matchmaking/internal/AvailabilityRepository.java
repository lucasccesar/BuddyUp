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
class AvailabilityRepository {
	private static final String SELECT_AVAILABILITY = """
			select id, player_id, md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid as game_id,
			       status, case when close_reason <> 'ACCOUNT_SUSPENDED' then close_reason end as close_reason,
			       revision, created_at, expires_at, closed_at, '%s' as kind
			from %s
			""";
	private static final String RECENT = "where player_id = ? and coalesce(closed_at, expires_at) > ?\n";
	private static final String RECENT_ORDER = "order by coalesce(closed_at, expires_at) desc, id desc";
	private final JdbcTemplate jdbc;

	AvailabilityRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	Availability find(AvailabilityKind kind, UUID id) {
		return find(kind, id, false);
	}

	Availability find(AvailabilityKind kind, UUID id, boolean lock) {
		return jdbc.query(select(kind) + "where id = ?" + (lock ? " for update" : ""), AvailabilityRepository::row, id)
				.stream().findFirst().orElse(null);
	}

	List<Availability> listOwn(UUID player, AvailabilityKind kind, OffsetDateTime since) {
		if (kind != null) return jdbc.query(select(kind) + RECENT + RECENT_ORDER, AvailabilityRepository::row, player, since);
		return jdbc.query("select * from (" + select(AvailabilityKind.SPOT_PLAYER) + RECENT + "union all "
				+ select(AvailabilityKind.RECURRING_PLAYER) + RECENT + ") items " + RECENT_ORDER,
				AvailabilityRepository::row, player, since, player, since);
	}

	void expirePrevious(AvailabilityKind kind, UUID player, OffsetDateTime now) {
		jdbc.update("""
				update %s set status = 'EXPIRED', revision = revision + 1
				where player_id = ? and status = 'ACTIVE' and expires_at <= ?
				""".formatted(table(kind)), player, now);
	}

	void expire(AvailabilityKind kind, UUID id, long cycle, OffsetDateTime now) {
		jdbc.update("""
				update %s set status = 'EXPIRED', revision = revision + 1
				where id = ? and lifecycle_cycle = ? and status = 'ACTIVE' and expires_at <= ?
				""".formatted(table(kind)), id, cycle, now);
	}

	long renew(Availability item, OffsetDateTime expiresAt) {
		return jdbc.queryForObject("""
				update %s set expires_at = ?, revision = revision + 1, lifecycle_cycle = lifecycle_cycle + 1
				where id = ? returning lifecycle_cycle
				""".formatted(table(item.kind())), Long.class, expiresAt, item.id());
	}

	boolean insert(AvailabilityKind kind, List<Availability> items, Map<UUID, Game> games) {
		var entries = items.stream().map(item -> {
			var game = games.get(item.gameId());
			return new Object[] {item.id(), item.playerId(), game.sourceCatalog(), game.rawId(), item.createdAt(), item.expiresAt()};
		}).toList();
		var writes = jdbc.batchUpdate("""
				insert into %s
				    (id, player_id, source_catalog, game_id, status, revision, created_at, expires_at)
				values (?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
				on conflict (player_id, source_catalog, game_id) where status = 'ACTIVE' do nothing
				""".formatted(table(kind)), entries);
		return Arrays.stream(writes).noneMatch(count -> count == 0);
	}

	void cancel(Availability item, OffsetDateTime now) {
		jdbc.update("""
				update %s
				set status = 'CLOSED', close_reason = 'PLAYER_CANCELLED', closed_at = ?, revision = revision + 1
				where id = ?
				""".formatted(table(item.kind())), now, item.id());
	}

	void closeSpotOnAcceptance(UUID player, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_availability
				set status = 'CLOSED', close_reason = 'INVITATION_ACCEPTED', closed_at = ?, revision = revision + 1
				where player_id = ? and status = 'ACTIVE' and expires_at > ?
				""", now, player, now);
	}

	void closeRecruitmentOnAcceptance(UUID availabilityId, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.recruitment_availability active
				set status = 'CLOSED', close_reason = 'INVITATION_ACCEPTED', closed_at = ?, revision = active.revision + 1
				from buddyup.recruitment_availability target
				where target.id = ? and active.player_id = target.player_id
				  and active.source_catalog = target.source_catalog and active.game_id = target.game_id
				  and active.status = 'ACTIVE' and active.expires_at > ?
				""", now, availabilityId, now);
	}

	private String select(AvailabilityKind kind) {
		return SELECT_AVAILABILITY.formatted(kind.name(), table(kind));
	}

	private String table(AvailabilityKind kind) {
		return switch (kind) {
			case SPOT_PLAYER -> "buddyup.spot_availability";
			case RECURRING_PLAYER -> "buddyup.recruitment_availability";
		};
	}

	private static Availability row(ResultSet row, int index) throws SQLException {
		return new Availability(row.getObject("id", UUID.class), AvailabilityKind.valueOf(row.getString("kind")),
				row.getObject("player_id", UUID.class), row.getObject("game_id", UUID.class),
				AvailabilityStatus.valueOf(row.getString("status")), row.getString("close_reason"), row.getLong("revision"),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class));
	}
}
