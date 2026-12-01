package com.buddyup.api.chat;

import java.time.OffsetDateTime;
import java.util.UUID;

public interface ChatModeration {
	boolean hideMessage(UUID interactionId, UUID messageId, OffsetDateTime now);
}
