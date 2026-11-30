package com.buddyup.api.accounts.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.accounts.internal.AccountRecovery.ReauthenticationPurpose;
import com.buddyup.api.accounts.internal.AccountSessions.Channel;
import com.buddyup.api.accounts.internal.AccountSessions.Credential;

@Service
class StaffRoleService {
	private final AccountSessions sessions;
	private final AccountRecovery recovery;
	private final StaffRoleRepository roles;
	private final Clock clock;

	StaffRoleService(AccountSessions sessions, AccountRecovery recovery, StaffRoleRepository roles, Clock clock) {
		this.sessions = sessions;
		this.recovery = recovery;
		this.roles = roles;
		this.clock = clock;
	}

	@Transactional
	void replaceAccountRoles(Credential credential, UUID accountId, List<StaffRole> requested, String reason, String proof) {
		var session = sessions.lockActive(credential, accountId);
		if (credential.channel() != Channel.WEB) throw RegistrationFailure.forbidden("ROLE_FORBIDDEN");
		roles.requirePermission(session.accountId(), StaffRole.OWNER);
		var now = OffsetDateTime.now(clock);
		recovery.consumeReauthentication(session, ReauthenticationPurpose.CHANGE_ROLES, proof, now);
		if (!roles.existsActiveAccount(accountId)) throw RegistrationFailure.accountNotFound();

		var previous = roles.roles(accountId);
		var replacement = requested.stream().map(StaffRole::name).sorted().toList();
		if (!previous.equals(replacement)) {
			roles.replace(accountId, replacement);
			recovery.invalidateRoleProofs(accountId, now);
		}
		roles.audit(session.accountId(), accountId, now, reason.strip(), previous, replacement);
	}
}
