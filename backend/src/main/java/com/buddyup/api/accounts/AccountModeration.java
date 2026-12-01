package com.buddyup.api.accounts;

import java.time.OffsetDateTime;
import java.util.UUID;

public interface AccountModeration {
	void lockForAction(UUID moderatorId, UUID subjectId);

	boolean hideProfile(UUID subjectId, OffsetDateTime now);

	boolean suspend(UUID moderatorId, UUID subjectId, OffsetDateTime now);
}
