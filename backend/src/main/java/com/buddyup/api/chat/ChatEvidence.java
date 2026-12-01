package com.buddyup.api.chat;

import java.util.UUID;

public interface ChatEvidence {
	UUID preserve(UUID reporterId, UUID interactionId, UUID messageId, long revision);

	class MessageUnavailable extends RuntimeException {}
}
