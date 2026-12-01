package com.buddyup.api.social.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;

@Service
class FriendshipService {
	private final FriendshipRepository friendships;
	private final ActivePlayers accounts;
	private final BlockRepository blocks;
	private final Clock clock;

	FriendshipService(FriendshipRepository friendships, ActivePlayers accounts, BlockRepository blocks, Clock clock) {
		this.friendships = friendships;
		this.accounts = accounts;
		this.blocks = blocks;
		this.clock = clock;
	}

	@Transactional
	Friendship createFriendship(UUID actor, UUID recipient) {
		if (actor.equals(recipient)) throw FriendshipFailure.invalidRequest();
		var active = lockAccounts(actor, recipient);
		if (!active.contains(recipient) || blocks.blockedBetween(actor, recipient)) {
			throw FriendshipFailure.recipientNotFound();
		}
		var now = now();
		var pending = new Friendship(UUID.randomUUID(), actor, recipient, FriendshipStatus.PENDING, now, now);
		if (!friendships.insert(pending)) throw new FriendshipFailure(HttpStatus.CONFLICT, "FRIENDSHIP_ALREADY_EXISTS");
		return pending;
	}

	FriendshipPage listFriendships(UUID actor, FriendshipStatus status, String cursor, int limit) {
		if (limit < 1 || limit > 100 || (status != null && status != FriendshipStatus.PENDING
				&& status != FriendshipStatus.ACCEPTED)) throw FriendshipFailure.invalidRequest();
		var rows = friendships.list(actor, status, FriendshipCursor.parse(cursor), limit + 1);
		if (rows.size() <= limit) return new FriendshipPage(rows, null);
		return new FriendshipPage(rows.subList(0, limit), FriendshipCursor.encode(rows.get(limit - 1)));
	}

	Friendship getFriendship(UUID actor, UUID id) {
		return findForPlayer(actor, id, false);
	}

	@Transactional
	Friendship transition(UUID actor, UUID id, FriendshipStatus next) {
		var existing = findForPlayer(actor, id, false);
		UUID other = actor.equals(existing.requesterId()) ? existing.recipientId() : existing.requesterId();
		var active = lockAccounts(actor, other);
		var current = findForPlayer(actor, id, true);
		if (next == FriendshipStatus.REMOVED) {
			if (current.status() == FriendshipStatus.REMOVED) return current;
			if (current.status() != FriendshipStatus.ACCEPTED) throw FriendshipFailure.stateConflict();
		} else {
			UUID authorized = next == FriendshipStatus.CANCELLED ? current.requesterId() : current.recipientId();
			if (!actor.equals(authorized)) throw FriendshipFailure.forbidden();
			if (current.status() != FriendshipStatus.PENDING) throw FriendshipFailure.stateConflict();
			if (next == FriendshipStatus.ACCEPTED && (!active.contains(other) || blocks.blockedBetween(actor, other))) {
				throw FriendshipFailure.recipientNotFound();
			}
		}
		return friendships.transition(id, next, now());
	}

	private Friendship findForPlayer(UUID actor, UUID id, boolean lock) {
		var friendship = friendships.find(id, lock);
		if (friendship == null || !friendship.includes(actor)) throw FriendshipFailure.notFound();
		return friendship;
	}

	private Set<UUID> lockAccounts(UUID actor, UUID other) {
		var active = accounts.lockActivePlayers(actor, other);
		if (!active.contains(actor)) throw new FriendshipFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		return active;
	}

	private OffsetDateTime now() {
		return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
	}
}
