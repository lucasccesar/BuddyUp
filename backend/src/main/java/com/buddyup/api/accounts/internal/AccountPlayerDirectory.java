package com.buddyup.api.accounts.internal;

import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;

@Repository
class AccountPlayerDirectory implements ActivePlayers {
	private final JdbcTemplate jdbc;

	AccountPlayerDirectory(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Set<UUID> activePlayers(Set<UUID> candidates) {
		if (candidates.isEmpty()) return Set.of();
		return Set.copyOf(jdbc.query("select id from buddyup.account where state = 'ACTIVE' and id = any(?)",
				statement -> statement.setArray(1, statement.getConnection().createArrayOf("uuid", candidates.toArray())),
				(row, index) -> row.getObject("id", UUID.class)));
	}

	@Override
	public boolean hasActiveProfile(UUID player) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (
				    select from buddyup.player_profile profile
				    join buddyup.account account on account.id = profile.account_id
				    where profile.account_id = ? and account.state = 'ACTIVE' and profile.moderation_hidden_at is null
				)
				""", Boolean.class, player));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Set<UUID> lockActivePlayers(UUID first, UUID second) {
		return lock(first, second, "for share");
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public Set<UUID> lockActivePlayersForUpdate(UUID first, UUID second) {
		return lock(first, second, "for no key update");
	}

	private Set<UUID> lock(UUID first, UUID second, String lockClause) {
		return Set.copyOf(jdbc.queryForList(
				"select id from buddyup.account where id in (?, ?) and state = 'ACTIVE' order by id " + lockClause,
				UUID.class, first, second));
	}
}
