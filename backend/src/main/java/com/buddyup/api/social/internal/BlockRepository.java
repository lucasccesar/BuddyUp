package com.buddyup.api.social.internal;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.social.PlayerBlocks;

@Repository
class BlockRepository implements PlayerBlocks {
	private final JdbcTemplate jdbc;

	BlockRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public boolean blockedBetween(UUID first, UUID second) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (
				    select from buddyup.social_hidden_players where viewer_id = ? and player_id = ?
				)
				""", Boolean.class, first, second));
	}

	boolean insert(UUID blocker, UUID blocked, OffsetDateTime now) {
		return jdbc.update("""
				insert into buddyup.account_block (blocker_id, blocked_id, created_at)
				values (?, ?, ?) on conflict do nothing
				""", blocker, blocked, now) == 1;
	}
}
