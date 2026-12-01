package com.buddyup.api.accounts.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.internal.AccountRecovery.ReauthenticationPurpose;
import com.buddyup.api.accounts.internal.AccountSessions.Channel;
import com.buddyup.api.accounts.internal.AccountSessions.Credential;
import com.buddyup.api.accounts.internal.SocialProviderClient.VerifiedIdentity;

@Service
class SocialAccounts {
	private final JdbcTemplate jdbc;
	private final SocialAuthorization authorization;
	private final AccountSessions sessions;
	private final AccountRecovery recovery;
	private final RegistrationService registration;
	private final PasswordEncoder passwords;
	private final Clock clock;

	SocialAccounts(JdbcTemplate jdbc, SocialAuthorization authorization, AccountSessions sessions, AccountRecovery recovery,
			RegistrationService registration, PasswordEncoder passwords, Clock clock) {
		this.jdbc = jdbc;
		this.authorization = authorization;
		this.sessions = sessions;
		this.recovery = recovery;
		this.registration = registration;
		this.passwords = passwords;
		this.clock = clock;
	}

	@Transactional
	AccountSessions.Login login(VerifiedIdentity identity, Channel channel, boolean rememberMe) {
		lockIdentity(identity);
		UUID linked = ownerOf(identity);
		var now = OffsetDateTime.now(clock);
		LoginAccount account;
		if (linked != null) {
			account = lockAccount("id", linked);
			if (account == null || !("ACTIVE".equals(account.stage()) || "PROFILE_REQUIRED".equals(account.stage()))
					|| !linked.equals(ownerOf(identity))) throw RegistrationFailure.invalidProof();
		} else {
			account = findOrCreate(identity, now);
			attach(account.id(), identity, now);
		}
		return sessions.issueLogin(account.id(), account.stage(), account.epoch(), channel, rememberMe);
	}

	@Transactional
	void link(Credential credential, SocialProvider provider, String proof, String reauthentication) {
		var identity = authorization.consume(proof, provider, credential.channel());
		lockIdentity(identity);
		var session = recovery.requireActiveAccount(credential);
		var now = OffsetDateTime.now(clock);
		recovery.consumeReauthentication(session, ReauthenticationPurpose.LINK_IDENTITY, reauthentication, now);
		attach(session.accountId(), identity, now);
	}

	@Transactional
	void unlink(Credential credential, SocialProvider provider, String reauthentication) {
		var session = recovery.requireActiveAccount(credential);
		var now = OffsetDateTime.now(clock);
		recovery.consumeReauthentication(session, ReauthenticationPurpose.UNLINK_IDENTITY, reauthentication, now);
		int total = jdbc.queryForObject("""
				select count(*) from buddyup.account_login_identity where account_id = ?
				""", Integer.class, session.accountId());
		int removed = jdbc.update("delete from buddyup.account_login_identity where account_id = ? and provider = ?",
				session.accountId(), provider.id());
		if (removed == 0) return;
		if ((!session.emailVerified() || session.passwordHash() == null) && total == 1) {
			throw RegistrationFailure.conflict("LAST_LOGIN_METHOD");
		}
		recovery.invalidateReauthentications(session.accountId(), now);
	}

	@Transactional
	void completeProfile(Credential credential, RegistrationProfile profile) {
		var session = sessions.lockActive(credential);
		if (!"PROFILE_REQUIRED".equals(session.stage())) throw RegistrationFailure.conflict("ACCOUNT_DATA_CONFLICT");
		registration.insertRequiredProfile(session.accountId(), profile);
		jdbc.update("update buddyup.account set state = 'ACTIVE', adult_declared_at = ? where id = ?",
				OffsetDateTime.now(clock), session.accountId());
	}

	@Transactional
	void setFirstPassword(Credential credential, String reauthentication, String password) {
		var session = recovery.requireActiveAccount(credential);
		recovery.consumeReauthentication(session, ReauthenticationPurpose.SET_PASSWORD, reauthentication, OffsetDateTime.now(clock));
		if (!session.emailVerified()) throw RegistrationFailure.conflict("EMAIL_CONFIRMATION_REQUIRED");
		if (session.passwordHash() != null) throw RegistrationFailure.conflict("PASSWORD_ALREADY_SET");
		jdbc.update("update buddyup.account set password_hash = ? where id = ?", passwords.encode(password), session.accountId());
	}

	private LoginAccount findOrCreate(VerifiedIdentity identity, OffsetDateTime now) {
		String email = identity.email();
		var existing = email == null ? null : lockAccount("email_normalized", email);
		if (existing != null) return eligibleForAutoLink(existing, identity);
		var id = UUID.randomUUID();
		int inserted = jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, state, created_at)
				values (?, ?, ?, 'PROFILE_REQUIRED', ?) on conflict on constraint uq_account_email do nothing
				""", id, identity.authoritative() ? email : null, identity.authoritative() ? now : null, now);
		if (inserted == 1) return new LoginAccount(id, "PROFILE_REQUIRED", 0, identity.authoritative());
		return eligibleForAutoLink(lockAccount("email_normalized", email), identity);
	}

	private LoginAccount eligibleForAutoLink(LoginAccount existing, VerifiedIdentity identity) {
		if (existing == null || !"ACTIVE".equals(existing.stage()) || !existing.emailVerified()
				|| identity.provider() != SocialProvider.GOOGLE || !identity.authoritative()) {
			throw RegistrationFailure.conflict("ACCOUNT_PROOF_REQUIRED");
		}
		return existing;
	}

	private LoginAccount lockAccount(String key, Object id) {
		return jdbc.query("""
				select id, state, session_epoch, email_verified_at is not null from buddyup.account where %s = ? for update
				""".formatted(key), (row, index) -> new LoginAccount(row.getObject(1, UUID.class), row.getString(2),
						row.getLong(3), row.getBoolean(4)), id).stream().findFirst().orElse(null);
	}

	private UUID ownerOf(VerifiedIdentity identity) {
		return jdbc.query("select account_id from buddyup.account_login_identity where provider = ? and subject = ?",
				(row, index) -> row.getObject(1, UUID.class), identity.provider().id(), identity.subject()).stream().findFirst().orElse(null);
	}

	private void lockIdentity(VerifiedIdentity identity) {
		jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", row -> { },
				"login-identity:" + identity.provider().id() + ":" + identity.subject());
	}

	private void attach(UUID account, VerifiedIdentity identity, OffsetDateTime now) {
		int inserted = jdbc.update("""
				insert into buddyup.account_login_identity (provider, subject, account_id, linked_at)
				values (?, ?, ?, ?) on conflict do nothing
				""", identity.provider().id(), identity.subject(), account, now);
		if (inserted == 0 && !account.equals(ownerOf(identity))) throw RegistrationFailure.conflict("IDENTITY_ALREADY_LINKED");
	}

	private record LoginAccount(UUID id, String stage, long epoch, boolean emailVerified) {}
}
