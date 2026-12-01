package com.buddyup.api.social.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.social.PlayerBlocked;

@Service
class BlockService {
	private final ActivePlayers accounts;
	private final BlockRepository blocks;
	private final FriendshipRepository friendships;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	BlockService(ActivePlayers accounts, BlockRepository blocks, FriendshipRepository friendships,
			ApplicationEventPublisher events, Clock clock) {
		this.accounts = accounts;
		this.blocks = blocks;
		this.friendships = friendships;
		this.events = events;
		this.clock = clock;
	}

	@Transactional
	void blockPlayer(UUID actor, UUID player) {
		if (actor.equals(player)) throw FriendshipFailure.invalidRequest();
		var active = accounts.lockActivePlayersForUpdate(actor, player);
		if (!active.contains(actor)) throw new FriendshipFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		if (!active.contains(player)) throw FriendshipFailure.recipientNotFound();
		var now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
		if (!blocks.insert(actor, player, now)) return;
		friendships.closeBetween(actor, player, now);
		events.publishEvent(new PlayerBlocked(actor, player, now));
	}
}
