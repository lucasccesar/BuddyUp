package com.buddyup.api.social.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;

enum FriendshipStatus { PENDING, ACCEPTED, DECLINED, CANCELLED, REMOVED }

record CreateFriendship(@NotNull UUID recipientId) {}

record Friendship(UUID id, UUID requesterId, UUID recipientId, FriendshipStatus status,
		OffsetDateTime createdAt, OffsetDateTime updatedAt) {
	boolean includes(UUID player) {
		return requesterId.equals(player) || recipientId.equals(player);
	}
}

record FriendshipPage(List<Friendship> items, String nextCursor) {}
