package com.buddyup.api.matchmaking;

import java.util.UUID;

public interface ChatInteractionLock {
	void lock(Kind kind, UUID interactionId, UUID publicationId);

	enum Kind { SPOT_APPLICATION, RECURRING_APPLICATION, SPOT_INVITATION, RECURRING_INVITATION }
}
