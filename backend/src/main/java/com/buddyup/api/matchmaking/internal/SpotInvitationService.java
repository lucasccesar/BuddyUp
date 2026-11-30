package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.accounts.MatchmakingProfiles;
import com.buddyup.api.catalog.CatalogProfileReferences;
import com.buddyup.api.catalog.MatchmakingCatalog;

@Service
class SpotInvitationService {
	private static final int LIFETIME_MINUTES = 30;
	private final SpotInvitationRepository invitations;
	private final SpotAvailabilityRepository availabilities;
	private final SpotPublicationRepository publications;
	private final SpotPublicationRules rules;
	private final ActivePlayers accounts;
	private final CatalogProfileReferences games;
	private final MatchmakingCatalog catalog;
	private final MatchmakingProfiles profiles;
	private final Clock clock;

	SpotInvitationService(SpotInvitationRepository invitations, SpotAvailabilityRepository availabilities,
			SpotPublicationRepository publications, SpotPublicationRules rules, ActivePlayers accounts,
			CatalogProfileReferences games, MatchmakingCatalog catalog, MatchmakingProfiles profiles, Clock clock) {
		this.invitations = invitations;
		this.availabilities = availabilities;
		this.publications = publications;
		this.rules = rules;
		this.accounts = accounts;
		this.games = games;
		this.catalog = catalog;
		this.profiles = profiles;
		this.clock = clock;
	}

	@Transactional
	InvitationView createInvitation(UUID actor, CreateInvitation request) {
		if (request.kind() != InvitationKind.SPOT || (request.publicationId() == null) != (request.positionId() == null)) {
			throw PublicationFailure.invalid();
		}
		var reference = findAvailability(request.availabilityId());
		UUID recipient = reference.playerId();
		if (actor.equals(recipient)) throw forbidden();
		var active = lockPlayers(actor, recipient);
		if (!active.contains(recipient)) throw SpotAvailabilityService.availabilityNotFound();
		var publication = publication(request.publicationId(), true);
		if (publication != null && !actor.equals(publication.ownerId())) throw forbidden();
		var now = now();
		var available = findAvailability(reference.id()).effectiveAt(now);
		if (!available.gameId().equals(request.gameId())) throw PublicationFailure.invalid();
		if (available.status() != AvailabilityStatus.ACTIVE) throw SpotAvailabilityService.availabilityConflict(available);
		checkEligibility(available.gameId(), recipient, publication, request.positionId(), now);
		var invite = new SpotInvitation(UUID.randomUUID(), available.id(), available.gameId(), actor, recipient,
				request.publicationId(), request.positionId(), InvitationStatus.PENDING, null, now, now.plusMinutes(LIFETIME_MINUTES),
				null, null);
		invitations.insert(invite);
		return invite.viewAt(now, publication);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	InvitationView getInteraction(UUID actor, UUID id) {
		var invite = visibleTo(actor, id);
		return invite.viewAt(now(), publication(invite.publicationId(), false));
	}

	@Transactional
	AcceptedInvitation acceptInteraction(UUID actor, UUID id) {
		var reference = visibleTo(actor, id);
		if (!actor.equals(reference.recipientId())) throw forbidden();
		var active = lockPlayers(actor, reference.inviterId());
		var publication = publication(reference.publicationId(), true);
		var now = now();
		var invite = visibleTo(actor, id);
		checkPending(invite, publication, now);
		if (!active.contains(invite.inviterId())) throw conflict(invite.viewAt(now, publication));
		checkEligibility(invite.gameId(), actor, publication, invite.positionId(), now);
		if (publication != null) publications.occupyPosition(publication.id(), invite.positionId(), now);
		invitations.transition(id, InvitationStatus.ACCEPTED, null, now);
		availabilities.closeOnAcceptance(actor, now);
		invitations.closeForOtherAcceptance(actor, now);
		return new AcceptedInvitation(id, InvitationStatus.ACCEPTED);
	}

	@Transactional
	InvitationView declineInteraction(UUID actor, UUID id) {
		return finishPending(actor, id, InvitationStatus.DECLINED, "RECIPIENT_DECLINED");
	}

	@Transactional
	InvitationView cancelInteraction(UUID actor, UUID id) {
		return finishPending(actor, id, InvitationStatus.CANCELLED, "ACTOR_CANCELLED");
	}

	private InvitationView finishPending(UUID actor, UUID id, InvitationStatus outcome, String reason) {
		var reference = visibleTo(actor, id);
		UUID authorized = outcome == InvitationStatus.DECLINED ? reference.recipientId() : reference.inviterId();
		if (!actor.equals(authorized)) throw forbidden();
		UUID other = actor.equals(reference.recipientId()) ? reference.inviterId() : reference.recipientId();
		lockPlayers(actor, other);
		var publication = publication(reference.publicationId(), true);
		var now = now();
		var invite = visibleTo(actor, id);
		checkPending(invite, publication, now);
		invitations.transition(id, outcome, reason, now);
		return visibleTo(actor, id).viewAt(now, publication);
	}

	private Set<UUID> lockPlayers(UUID actor, UUID other) {
		var active = accounts.lockActivePlayersForUpdate(actor, other);
		if (!active.contains(actor)) throw new PublicationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		return active;
	}

	private SpotAvailability findAvailability(UUID id) {
		var availability = availabilities.find(id);
		if (availability == null) throw SpotAvailabilityService.availabilityNotFound();
		return availability;
	}

	private SpotInvitation visibleTo(UUID actor, UUID id) {
		var invite = invitations.find(id);
		if (invite == null || !invite.includes(actor)) {
			throw new PublicationFailure(HttpStatus.NOT_FOUND, "INTERACTION_NOT_FOUND");
		}
		return invite;
	}

	private PublicationRow publication(UUID id, boolean lock) {
		if (id == null) return null;
		var publication = publications.find(id, lock);
		if (publication == null) throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		return publication;
	}

	private void checkPending(SpotInvitation invite, PublicationRow publication, OffsetDateTime now) {
		var current = invite.viewAt(now, publication);
		if (current.status() == InvitationStatus.EXPIRED) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "INTERACTION_EXPIRED");
		}
		if (current.status() != InvitationStatus.PENDING) throw conflict(current);
	}

	private void checkEligibility(UUID gameId, UUID recipient, PublicationRow publication, UUID positionId,
			OffsetDateTime now) {
		if (publication == null) {
			if (games.game(gameId).isEmpty()) throw PublicationFailure.incompatible();
			return;
		}
		if (!publication.gameId().equals(gameId)) throw PublicationFailure.invalid();
		var current = publication.effectiveAt(now);
		var positions = publications.positions(publication.id());
		var position = positions.stream().filter(candidate -> candidate.id().equals(positionId)).findFirst().orElse(null);
		if (current.status() != PublicationStatus.OPEN || position == null || position.open() <= 0) {
			long open = current.status() == PublicationStatus.OPEN
					? positions.stream().mapToLong(PublicationPositionRow::open).sum() : 0;
			throw new PublicationFailure(HttpStatus.CONFLICT, "SLOT_UNAVAILABLE", Map.of("publicationId", current.id(),
					"status", current.status(), "revision", current.revision(), "openSlots", open));
		}
		var mode = catalog.activeMode(gameId, current.modeId());
		if (mode == null || !rules.canApply(mode, position, profiles.gamePreferences(recipient, gameId, current.modeId()))) {
			throw PublicationFailure.incompatible();
		}
	}

	private PublicationFailure forbidden() {
		return new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
	}

	private PublicationFailure conflict(InvitationView invitation) {
		return new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT", Map.of("interactionId", invitation.id(),
				"status", invitation.status()));
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}
}
