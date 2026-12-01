package com.buddyup.api.matchmaking;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface MatchmakingConnections {
	Optional<Connection> findConnection(UUID interactionId);

	record Connection(UUID id, UUID gameId, UUID initiatorId, UUID recipientId, OffsetDateTime acceptedAt,
			boolean accepted) {
		public boolean includes(UUID player) {
			return initiatorId.equals(player) || recipientId.equals(player);
		}

		public UUID otherParticipant(UUID player) {
			return initiatorId.equals(player) ? recipientId : initiatorId;
		}
	}
}
