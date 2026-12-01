package com.buddyup.api.social.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.AccountDeleted;

@Repository
class FriendshipRepository {
	private final JdbcTemplate jdbc;

	FriendshipRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void closeForDeletedAccount(AccountDeleted event) {
		jdbc.update("""
				with affected as (
				    select id from buddyup.friendship where status in ('PENDING', 'ACCEPTED')
				    and (requester_id = ? or recipient_id = ?) order by id for update
				)
				update buddyup.friendship f
				set status = case f.status when 'PENDING' then 'CANCELLED' else 'REMOVED' end, updated_at = ?
				from affected where f.id = affected.id
				""", event.playerId(), event.playerId(), event.occurredAt());
	}

	boolean insert(Friendship friendship) {
		return jdbc.update("""
				insert into buddyup.friendship (id, requester_id, recipient_id, status, created_at, updated_at)
				values (?, ?, ?, 'PENDING', ?, ?)
				on conflict (first_player_id, second_player_id) where status in ('PENDING', 'ACCEPTED') do nothing
				""", friendship.id(), friendship.requesterId(), friendship.recipientId(), friendship.createdAt(),
				friendship.updatedAt()) == 1;
	}

	void closeBetween(UUID first, UUID second, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.friendship
				set status = case status when 'PENDING' then 'CANCELLED' else 'REMOVED' end, updated_at = ?
				where first_player_id = least(?::uuid, ?::uuid) and second_player_id = greatest(?::uuid, ?::uuid)
				  and status in ('PENDING', 'ACCEPTED')
				""", now, first, second, first, second);
	}

	Friendship find(UUID id, boolean lock) {
		String sql = """
				select id, requester_id, recipient_id, status, created_at, updated_at
				from buddyup.friendship where id = ?
				""";
		return jdbc.query(sql + (lock ? "for update" : ""), FriendshipRepository::row, id)
				.stream().findFirst().orElse(null);
	}

	List<Friendship> list(UUID player, FriendshipStatus status, FriendshipCursor cursor, int limit) {
		var arguments = new ArrayList<Object>();
		arguments.add(player);
		arguments.add(player);
		String statusFilter = "";
		String cursorFilter = "";
		if (status != null) {
			statusFilter = "and status = ?";
			arguments.add(status.name());
		}
		if (cursor != null) {
			cursorFilter = "and (created_at, id) < (?, ?)";
			arguments.add(cursor.createdAt());
			arguments.add(cursor.id());
		}
		arguments.add(limit);
		return jdbc.query("""
				select id, requester_id, recipient_id, status, created_at, updated_at
				from (
				    select id, requester_id, recipient_id, status, created_at, updated_at
				    from buddyup.friendship where requester_id = ?
				    union all
				    select id, requester_id, recipient_id, status, created_at, updated_at
				    from buddyup.friendship where recipient_id = ?
				) as participation
				where status in ('PENDING', 'ACCEPTED') %s %s
				order by created_at desc, id desc limit ?
				""".formatted(statusFilter, cursorFilter), FriendshipRepository::row, arguments.toArray());
	}

	Friendship transition(UUID id, FriendshipStatus status, OffsetDateTime updatedAt) {
		return jdbc.queryForObject("""
				update buddyup.friendship set status = ?, updated_at = ? where id = ?
				returning id, requester_id, recipient_id, status, created_at, updated_at
				""", FriendshipRepository::row, status.name(), updatedAt, id);
	}

	private static Friendship row(ResultSet row, int index) throws SQLException {
		return new Friendship(row.getObject("id", UUID.class), row.getObject("requester_id", UUID.class),
				row.getObject("recipient_id", UUID.class), FriendshipStatus.valueOf(row.getString("status")),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("updated_at", OffsetDateTime.class));
	}
}
