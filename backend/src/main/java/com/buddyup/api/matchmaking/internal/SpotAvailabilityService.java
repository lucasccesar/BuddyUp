package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.catalog.CatalogProfileReferences;

@Service
class SpotAvailabilityService {
	private static final int LIFETIME_MINUTES = 20;
	private static final int RECENT_DAYS = 7;
	private final SpotAvailabilityRepository availabilities;
	private final SpotInvitationRepository invitations;
	private final ActivePlayers accounts;
	private final CatalogProfileReferences catalog;
	private final Clock clock;

	SpotAvailabilityService(SpotAvailabilityRepository availabilities, SpotInvitationRepository invitations,
			ActivePlayers accounts, CatalogProfileReferences catalog, Clock clock) {
		this.availabilities = availabilities;
		this.invitations = invitations;
		this.accounts = accounts;
		this.catalog = catalog;
		this.clock = clock;
	}

	@Transactional
	AvailabilityBatch createAvailabilities(UUID player, CreateAvailability request) {
		var ids = new HashSet<>(request.gameIds());
		if (request.kind() != AvailabilityKind.SPOT_PLAYER || ids.size() != request.gameIds().size()) {
			throw PublicationFailure.invalid();
		}
		lockPlayer(player);
		var games = catalog.games(ids);
		if (games.size() != ids.size()) throw PublicationFailure.invalid();
		var now = now();
		availabilities.expirePrevious(player, now);
		var items = request.gameIds().stream().map(gameId -> new SpotAvailability(UUID.randomUUID(),
				AvailabilityKind.SPOT_PLAYER, player, gameId, AvailabilityStatus.ACTIVE, null, 1, now,
				now.plusMinutes(LIFETIME_MINUTES))).toList();
		if (!availabilities.insert(items, games)) throw new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT");
		return new AvailabilityBatch(items);
	}

	AvailabilityBatch listOwnAvailabilities(UUID player, AvailabilityKind kind) {
		if (kind == AvailabilityKind.RECURRING_PLAYER) return new AvailabilityBatch(List.of());
		var now = now();
		return new AvailabilityBatch(availabilities.listOwn(player, now.minusDays(RECENT_DAYS)).stream()
				.map(item -> item.effectiveAt(now)).toList());
	}

	SpotAvailability getAvailability(UUID id) {
		return find(id).effectiveAt(now());
	}

	@Transactional
	SpotAvailability cancelAvailability(UUID player, UUID id) {
		if (!find(id).playerId().equals(player)) throw new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		lockPlayer(player);
		var now = now();
		var item = find(id).effectiveAt(now);
		if ("PLAYER_CANCELLED".equals(item.closeReason())) return item;
		if (item.status() != AvailabilityStatus.ACTIVE) throw availabilityConflict(item);
		availabilities.cancel(id, now);
		invitations.closeForCancellation(id, now);
		return find(id);
	}

	private void lockPlayer(UUID player) {
		if (!accounts.lockActivePlayersForUpdate(player, player).contains(player)) {
			throw new PublicationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		}
	}

	private SpotAvailability find(UUID id) {
		var item = availabilities.find(id);
		if (item == null) throw availabilityNotFound();
		return item;
	}

	static PublicationFailure availabilityNotFound() {
		return new PublicationFailure(HttpStatus.NOT_FOUND, "AVAILABILITY_NOT_FOUND");
	}

	static PublicationFailure availabilityConflict(SpotAvailability item) {
		return new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT", Map.of("availabilityId", item.id(),
				"status", item.status(), "revision", item.revision()));
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}
}
