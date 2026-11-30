package com.buddyup.api.accounts;

import java.util.UUID;

public interface StaffAuthorization {
	void requirePermission(UUID authenticatedAccountId, StaffRole role);
}
