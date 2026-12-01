package com.buddyup.api.accounts.internal;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.StaffAuthorization;
import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.accounts.internal.AccountSessions.Channel;
import com.buddyup.api.accounts.internal.AccountSessions.Credential;
import com.buddyup.api.catalog.CatalogAdministration;
import com.buddyup.api.catalog.CatalogAdministration.BatchDetails;
import com.buddyup.api.catalog.CatalogAdministration.BatchPage;

@Service
class CatalogStaffService {
	private final AccountSessions sessions;
	private final StaffAuthorization roles;
	private final CatalogAdministration catalog;

	CatalogStaffService(AccountSessions sessions, StaffAuthorization roles, CatalogAdministration catalog) {
		this.sessions = sessions;
		this.roles = roles;
		this.catalog = catalog;
	}

	BatchPage listBatches(Credential credential, String cursor, int limit) {
		verifyAccess(credential);
		return catalog.listBatches(cursor, limit);
	}

	BatchDetails getBatch(Credential credential, UUID batch) {
		verifyAccess(credential);
		return catalog.getBatch(batch);
	}

	void verifyAccess(Credential credential) {
		var session = sessions.current(credential);
		if (credential.channel() != Channel.WEB) throw RegistrationFailure.forbidden("ROLE_FORBIDDEN");
		roles.requirePermission(session.accountId(), StaffRole.CATALOG);
	}

	@Transactional
	BatchDetails applyBatch(Credential credential, UUID batch, String reason) {
		return catalog.applyBatch(batch, lockAuthorizedActor(credential), reason.strip());
	}

	@Transactional
	void deactivateMode(Credential credential, UUID mode, String reason) {
		catalog.deactivateMode(mode, lockAuthorizedActor(credential), reason.strip());
	}

	private UUID lockAuthorizedActor(Credential credential) {
		if (credential.channel() != Channel.WEB) throw RegistrationFailure.forbidden("ROLE_FORBIDDEN");
		catalog.lockForChange();
		var actor = sessions.lockActive(credential).accountId();
		roles.requirePermission(actor, StaffRole.CATALOG);
		return actor;
	}
}
