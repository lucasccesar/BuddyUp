package com.buddyup.api.chat;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface ChatEvidence {
	UUID preserve(UUID reporterId, UUID interactionId, UUID messageId, long revision);

	Optional<MessageSnapshot> findPreserved(UUID reporterId, UUID interactionId, UUID messageId, long revision);

	record MessageSnapshot(UUID authorId, String text, OffsetDateTime messageCreatedAt, OffsetDateTime capturedAt) {}

	class MessageUnavailable extends RuntimeException {}

	class RevisionUnavailable extends MessageUnavailable {}
}
