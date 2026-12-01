package com.buddyup.api.notifications;

import java.time.OffsetDateTime;
import java.util.UUID;

public interface ActivityNotices {
	void record(Notice notice);

	record Notice(UUID recipientId, String kind, UUID interactionId, UUID publicationId,
			long publicationRevision, OffsetDateTime occurredAt, OffsetDateTime actionableUntil) {}
}
