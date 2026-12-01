package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.UUID;

public interface PublicationModeration {
	boolean withdrawPublication(UUID publicationId, boolean remove, OffsetDateTime now);
}
