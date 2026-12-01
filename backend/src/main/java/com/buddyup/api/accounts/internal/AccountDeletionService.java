package com.buddyup.api.accounts.internal;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.AccountDeleted;
import com.buddyup.api.accounts.internal.AccountRecovery.ReauthenticationPurpose;
import com.buddyup.api.accounts.internal.AccountSessions.Credential;
import com.buddyup.api.catalog.MatchmakingCatalog;

@Service
class AccountDeletionService {
	private final AccountRecovery recovery;
	private final AccountSessions sessions;
	private final MatchmakingCatalog catalog;
	private final JdbcTemplate jdbc;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	AccountDeletionService(AccountRecovery recovery, AccountSessions sessions, MatchmakingCatalog catalog, JdbcTemplate jdbc,
			ApplicationEventPublisher events, Clock clock) {
		this.recovery = recovery;
		this.sessions = sessions;
		this.catalog = catalog;
		this.jdbc = jdbc;
		this.events = events;
		this.clock = clock;
	}

	@Transactional
	void deleteAccount(Credential credential, String reauthentication) {
		catalog.lockForPublication();
		var session = recovery.requireActiveAccount(credential);
		var player = session.accountId();
		var now = OffsetDateTime.now(clock);
		recovery.consumeReauthentication(session, ReauthenticationPurpose.DELETE_ACCOUNT, reauthentication, now);
		var email = session.email();
		jdbc.update("""
				delete from buddyup.auth_challenge where account_id = ?
				or (kind in ('REGISTRATION_EMAIL', 'REGISTRATION_PROOF') and account_id is null and email_normalized = ?)
				""", player, email);
		jdbc.update("delete from buddyup.email_change_notice where previous_email = ? or new_email = ?", email, email);
		jdbc.update("delete from buddyup.account_login_identity where account_id = ?", player);
		jdbc.update("delete from buddyup.account_staff_role where account_id = ?", player);
		jdbc.update("delete from buddyup.profile_language where profile_id = ?", player);
		jdbc.update("delete from buddyup.player_game_profile where account_id = ?", player);
		jdbc.update("delete from buddyup.player_profile where account_id = ?", player);
		sessions.revokeAll(player, now);
		jdbc.update("""
				update buddyup.account set state = 'DELETED', deleted_at = ?, session_epoch = session_epoch + 1,
				    email_normalized = null, email_verified_at = null, password_hash = null,
				    adult_declared_at = null, policy_version = null
				where id = ?
				""", now, player);
		events.publishEvent(new AccountDeleted(player, now));
	}
}
