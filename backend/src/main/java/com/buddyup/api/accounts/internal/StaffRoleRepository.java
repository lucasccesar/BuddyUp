package com.buddyup.api.accounts.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.accounts.StaffAuthorization;
import com.buddyup.api.accounts.StaffRole;

@Repository
class StaffRoleRepository implements StaffAuthorization {
	private final JdbcTemplate jdbc;

	StaffRoleRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public void requirePermission(UUID authenticatedAccountId, StaffRole role) {
		boolean permitted = Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (
				    select from buddyup.account_staff_role grant_row join buddyup.account account on account.id = grant_row.account_id
				    where account.id = ? and account.state = 'ACTIVE' and grant_row.role in (?, 'OWNER')
				)
				""", Boolean.class, authenticatedAccountId, role.name()));
		if (!permitted) throw RegistrationFailure.forbidden("ROLE_FORBIDDEN");
	}

	boolean existsActiveAccount(UUID id) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (select from buddyup.account where id = ? and state = 'ACTIVE')
				""", Boolean.class, id));
	}

	List<String> roles(UUID accountId) {
		return jdbc.queryForList("select role from buddyup.account_staff_role where account_id = ? order by role",
				String.class, accountId);
	}

	void replace(UUID accountId, List<String> roles) {
		String[] values = roles.toArray(String[]::new);
		jdbc.update("delete from buddyup.account_staff_role where account_id = ? and not (role = any(?))",
				accountId, values);
		jdbc.update("""
				insert into buddyup.account_staff_role (account_id, role)
				select ?, role from unnest(?::text[]) as granted(role) on conflict (account_id, role) do nothing
				""", accountId, values);
	}

	void audit(UUID actor, UUID target, OffsetDateTime now, String reason, List<String> before, List<String> after) {
		jdbc.update("""
				insert into buddyup.staff_role_audit (id, actor_id, target_id, occurred_at, reason, roles_before, roles_after)
				values (?, ?, ?, ?, ?, ?, ?)
				""", UUID.randomUUID(), actor, target, now, reason, before.toArray(String[]::new), after.toArray(String[]::new));
	}
}
