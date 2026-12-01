package com.buddyup.api.recognition.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.catalog.CatalogProfileReferences;
import com.buddyup.api.matchmaking.MatchmakingConnections;
import com.buddyup.api.matchmaking.MatchmakingConnections.Connection;
import com.buddyup.api.social.PlayerBlocks;

@Service
class ComplimentService {
	private final MatchmakingConnections connections;
	private final CatalogProfileReferences catalog;
	private final ActivePlayers accounts;
	private final ComplimentRepository compliments;
	private final PlayerBlocks blocks;
	private final Clock clock;

	ComplimentService(MatchmakingConnections connections, CatalogProfileReferences catalog, ActivePlayers accounts,
			ComplimentRepository compliments, PlayerBlocks blocks, Clock clock) {
		this.connections = connections;
		this.catalog = catalog;
		this.accounts = accounts;
		this.compliments = compliments;
		this.blocks = blocks;
		this.clock = clock;
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	ComplimentOptions getComplimentOptions(UUID player, UUID interactionId) {
		var connection = visibleConnection(player, interactionId);
		var categories = catalog.game(connection.gameId()).map(game -> compliments.categoryCodes(game, false)).orElse(List.of());
		boolean sent = compliments.sentBy(interactionId).contains(player);
		boolean canSend = !sent && !categories.isEmpty() && RecognitionWindow.isOpen(connection, OffsetDateTime.now(clock))
				&& !blocks.blockedBetween(connection.initiatorId(), connection.recipientId())
				&& accounts.activePlayers(Set.of(connection.initiatorId(), connection.recipientId())).size() == 2;
		var expiresAt = connection.acceptedAt() == null ? null : RecognitionWindow.expiresAt(connection.acceptedAt());
		return new ComplimentOptions(connection.gameId(), canSend, sent, expiresAt, categories);
	}

	@Transactional
	void sendCompliment(UUID sender, UUID interactionId, CreateCompliment input) {
		var choices = input.categoryCodes();
		if (new HashSet<>(choices).size() != choices.size()) throw ComplimentFailure.invalid();
		var reference = visibleConnection(sender, interactionId);
		var recipient = reference.otherParticipant(sender);
		var active = accounts.lockActivePlayersForUpdate(sender, recipient);
		if (!active.contains(sender)) throw new ComplimentFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		var connection = visibleConnection(sender, interactionId);
		if (active.size() != 2 || !connection.accepted() || connection.acceptedAt() == null
				|| blocks.blockedBetween(sender, recipient)) {
			throw new ComplimentFailure(HttpStatus.CONFLICT, "STATE_CONFLICT");
		}
		var now = OffsetDateTime.now(clock);
		if (!RecognitionWindow.isOpen(connection, now)) {
			throw new ComplimentFailure(HttpStatus.CONFLICT, "INTERACTION_EXPIRED");
		}
		var game = catalog.game(connection.gameId()).orElseThrow(ComplimentFailure::invalid);
		if (!new HashSet<>(compliments.categoryCodes(game, true)).containsAll(choices)) throw ComplimentFailure.invalid();
		if (!compliments.record(interactionId, sender, recipient, game, choices, now)) {
			throw new ComplimentFailure(HttpStatus.CONFLICT, "COMPLIMENT_ALREADY_SENT");
		}
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	ComplimentTotals getProfileCompliments(UUID viewer, UUID player) {
		if (!accounts.hasActiveProfile(player) || blocks.blockedBetween(viewer, player)) {
			throw new ComplimentFailure(HttpStatus.NOT_FOUND, "PROFILE_NOT_FOUND");
		}
		return new ComplimentTotals(compliments.totals(player));
	}

	private Connection visibleConnection(UUID player, UUID interactionId) {
		return connections.findConnection(interactionId).filter(connection -> connection.includes(player))
				.orElseThrow(() -> new ComplimentFailure(HttpStatus.NOT_FOUND, "INTERACTION_NOT_FOUND"));
	}
}
