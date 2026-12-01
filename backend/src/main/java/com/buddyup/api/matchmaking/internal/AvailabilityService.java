package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.catalog.CatalogProfileReferences;
import com.buddyup.api.matchmaking.FriendActivityOpened;

@Service
class AvailabilityService {
	private static final int RECENT_DAYS = 7;
	private final AvailabilityRepository availabilities;
	private final DiscoveryRepository discovery;
	private final InvitationRepository invitations;
	private final ActivePlayers accounts;
	private final CatalogProfileReferences catalog;
	private final EncounterLifecycle lifecycle;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	AvailabilityService(AvailabilityRepository availabilities, InvitationRepository invitations,
			ActivePlayers accounts, CatalogProfileReferences catalog, DiscoveryRepository discovery, EncounterLifecycle lifecycle,
			ApplicationEventPublisher events, Clock clock) {
		this.availabilities = availabilities;
		this.discovery = discovery;
		this.invitations = invitations;
		this.accounts = accounts;
		this.catalog = catalog;
		this.lifecycle = lifecycle;
		this.events = events;
		this.clock = clock;
	}

	@Transactional
	AvailabilityBatch createAvailabilities(UUID player, CreateAvailability request) {
		var ids = new HashSet<>(request.gameIds());
		if (ids.size() != request.gameIds().size()) {
			throw PublicationFailure.invalid();
		}
		lockPlayer(player);
		var games = catalog.games(ids);
		if (games.size() != ids.size()) throw PublicationFailure.invalid();
		var now = now();
		var kind = request.kind();
		var lifecycleKind = EncounterLifecycle.Kind.valueOf(kind.name());
		var expiresAt = now.plus(lifecycleKind.duration);
		availabilities.expirePrevious(kind, player, now);
		var items = request.gameIds().stream().map(gameId -> new Availability(UUID.randomUUID(),
				kind, player, gameId, AvailabilityStatus.ACTIVE, null, 1, now, expiresAt)).toList();
		if (!availabilities.insert(kind, items, games)) throw new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT");
		items.forEach(item -> lifecycle.schedule(lifecycleKind, item.id(), 1, expiresAt));
		items.forEach(item -> events.publishEvent(new FriendActivityOpened(player, null, item.id(), now, expiresAt)));
		return new AvailabilityBatch(items);
	}

	AvailabilityBatch listOwnAvailabilities(UUID player, AvailabilityKind kind) {
		var now = now();
		return new AvailabilityBatch(availabilities.listOwn(player, kind, now.minusDays(RECENT_DAYS)).stream()
				.map(item -> item.effectiveAt(now)).toList());
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	Availability getAvailability(UUID viewer, UUID id) {
		var item = find(id);
		if (!discovery.canView(viewer, item.playerId())) throw availabilityNotFound();
		return item.effectiveAt(now());
	}

	@Transactional
	Availability cancelAvailability(UUID player, UUID id) {
		var reference = find(id);
		if (!reference.playerId().equals(player)) throw new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		lockPlayer(player);
		var locked = availabilities.find(reference.kind(), id, true);
		var now = now();
		var item = locked.effectiveAt(now);
		if ("PLAYER_CANCELLED".equals(item.closeReason())) return item;
		if (item.status() != AvailabilityStatus.ACTIVE) throw availabilityConflict(item);
		availabilities.cancel(item, now);
		invitations.closeForCancellation(item, now);
		return availabilities.find(item.kind(), id);
	}

	@Transactional
	Availability renewAvailability(UUID player, UUID id) {
		var reference = find(id);
		if (!reference.playerId().equals(player)) throw new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		lockPlayer(player);
		var item = availabilities.find(reference.kind(), id, true).effectiveAt(now());
		if (item.status() != AvailabilityStatus.ACTIVE) throw availabilityConflict(item);
		if (catalog.game(item.gameId()).isEmpty()) throw PublicationFailure.incompatible();
		var kind = EncounterLifecycle.Kind.valueOf(item.kind().name());
		var expiresAt = item.expiresAt().plus(kind.duration);
		var cycle = availabilities.renew(item, expiresAt);
		lifecycle.schedule(kind, item.id(), cycle, expiresAt);
		return availabilities.find(item.kind(), id);
	}

	private void lockPlayer(UUID player) {
		if (!accounts.lockActivePlayersForUpdate(player, player).contains(player)) {
			throw new PublicationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		}
	}

	private Availability find(UUID id) {
		var item = availabilities.find(AvailabilityKind.SPOT_PLAYER, id);
		if (item == null) item = availabilities.find(AvailabilityKind.RECURRING_PLAYER, id);
		if (item == null) throw availabilityNotFound();
		return item;
	}

	static PublicationFailure availabilityNotFound() {
		return new PublicationFailure(HttpStatus.NOT_FOUND, "AVAILABILITY_NOT_FOUND");
	}

	static PublicationFailure availabilityConflict(Availability item) {
		return new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT", Map.of("availabilityId", item.id(),
				"status", item.status(), "revision", item.revision()));
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}
}
