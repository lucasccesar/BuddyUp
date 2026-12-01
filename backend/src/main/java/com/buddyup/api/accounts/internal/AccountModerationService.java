package com.buddyup.api.accounts.internal;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.AccountModeration;
import com.buddyup.api.accounts.AccountSuspended;
import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.catalog.MatchmakingCatalog;

@Service
@Transactional(propagation = Propagation.MANDATORY)
class AccountModerationService implements AccountModeration {
	private final JdbcTemplate jdbc;
	private final MatchmakingCatalog catalog;
	private final StaffRoleRepository staff;
	private final AccountSessions sessions;
	private final ApplicationEventPublisher events;

	AccountModerationService(JdbcTemplate jdbc, MatchmakingCatalog catalog, StaffRoleRepository staff,
			AccountSessions sessions, ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.catalog = catalog;
		this.staff = staff;
		this.sessions = sessions;
		this.events = events;
	}

	@Override
	public void lockForAction(UUID moderator, UUID subject) {
		catalog.lockForPublication();
		jdbc.queryForList("select id from buddyup.account where id in (?, ?) order by id for update",
				UUID.class, moderator, subject);
		staff.requirePermission(moderator, StaffRole.MODERATION);
	}

	@Override
	public boolean hideProfile(UUID subject, OffsetDateTime now) {
		return jdbc.update("""
				update buddyup.player_profile set moderation_hidden_at = ?
				where account_id = ? and moderation_hidden_at is null
				""", now, subject) == 1;
	}

	@Override
	public boolean suspend(UUID moderator, UUID subject, OffsetDateTime now) {
		var subjectRoles = staff.roles(subject);
		if (moderator.equals(subject) || subjectRoles.contains(StaffRole.OWNER.name())) {
			throw RegistrationFailure.forbidden("ROLE_FORBIDDEN");
		}
		if (!subjectRoles.isEmpty()) staff.requirePermission(moderator, StaffRole.OWNER);
		int updated = jdbc.update("""
				update buddyup.account set state = 'SUSPENDED', suspended_at = ?, session_epoch = session_epoch + 1
				where id = ? and state in ('ACTIVE', 'PROFILE_REQUIRED')
				""", now, subject);
		if (updated == 0) return false;
		sessions.revokeAll(subject, now);
		jdbc.update("delete from buddyup.auth_challenge where account_id = ?", subject);
		events.publishEvent(new AccountSuspended(subject, now));
		return true;
	}
}
