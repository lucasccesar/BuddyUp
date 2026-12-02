package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.accounts.MatchmakingProfiles;
import com.buddyup.api.accounts.MatchmakingProfiles.GamePreferences;
import com.buddyup.api.catalog.CatalogProfileReferences;
import com.buddyup.api.catalog.MatchmakingCatalog;
import com.buddyup.api.catalog.MatchmakingCatalog.Mode;
import com.buddyup.api.matchmaking.ConnectionAccepted;
import com.buddyup.api.matchmaking.ConnectionAccepted.Area;
import com.buddyup.api.matchmaking.ConnectionAccepted.FilledVacancy;
import com.buddyup.api.matchmaking.InvitationDelivery;
import com.buddyup.api.matchmaking.InvitationNoticeRequested;

@Service
class InvitationService implements InvitationDelivery {
	private final InvitationRepository invitations;
	private final AvailabilityRepository availabilities;
	private final PublicationRepository publications;
	private final ApplicationService applications;
	private final PublicationRules rules;
	private final ActivePlayers accounts;
	private final CatalogProfileReferences games;
	private final MatchmakingCatalog catalog;
	private final MatchmakingProfiles profiles;
	private final ApplicationEventPublisher events;
	private final Clock clock;
	private final DiscoveryRepository discovery;

	InvitationService(InvitationRepository invitations, AvailabilityRepository availabilities,
			PublicationRepository publications, ApplicationService applications, PublicationRules rules, ActivePlayers accounts,
			CatalogProfileReferences games, MatchmakingCatalog catalog, MatchmakingProfiles profiles,
			ApplicationEventPublisher events, Clock clock, DiscoveryRepository discovery) {
		this.invitations = invitations;
		this.availabilities = availabilities;
		this.publications = publications;
		this.applications = applications;
		this.rules = rules;
		this.accounts = accounts;
		this.games = games;
		this.catalog = catalog;
		this.profiles = profiles;
		this.events = events;
		this.clock = clock;
		this.discovery = discovery;
	}

	@Transactional
	InteractionView createInvitation(UUID actor, CreateInvitation request) {
		var kind = request.kind();
		boolean linked = request.publicationId() != null;
		if (linked != (request.positionId() != null) || !linked && kind == InvitationKind.RECURRING) {
			throw PublicationFailure.invalid();
		}
		var reference = findAvailability(kind.availabilityKind, request.availabilityId());
		UUID recipient = reference.playerId();
		if (actor.equals(recipient)) throw forbidden();
		var active = lockPlayers(actor, recipient);
		if (!active.contains(recipient) || !discovery.canView(actor, recipient)) {
			throw AvailabilityService.availabilityNotFound();
		}
		var publication = publication(kind, request.publicationId(), true);
		if (publication != null && !actor.equals(publication.ownerId())) throw forbidden();
		var now = now();
		var available = findAvailability(kind.availabilityKind, reference.id()).effectiveAt(now);
		if (!available.gameId().equals(request.gameId())) throw PublicationFailure.invalid();
		if (available.status() != AvailabilityStatus.ACTIVE) throw AvailabilityService.availabilityConflict(available);
		checkEligibility(available.gameId(), recipient, publication, request.positionId(), now);
		var expiresAt = now.plus(kind.lifetime);
		if (kind == InvitationKind.RECURRING && publication.expiresAt().isBefore(expiresAt)) expiresAt = publication.expiresAt();
		var invite = new Invitation(UUID.randomUUID(), kind, available.id(), available.gameId(), actor, recipient,
				request.publicationId(), request.positionId(), InteractionStatus.PENDING, null, now, expiresAt,
				null, null);
		invitations.insert(invite);
		var actionableUntil = publication != null && publication.expiresAt().isBefore(expiresAt)
				? publication.expiresAt() : expiresAt;
		events.publishEvent(new InvitationNoticeRequested(recipient, invite.id(), invite.publicationId(), now, actionableUntil));
		return invite.viewAt(now, publication);
	}

	@Override
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public boolean canAcceptInvitation(UUID recipient, UUID id) {
		try {
			var invite = visibleTo(recipient, id);
			if (!invite.recipientId().equals(recipient)
					|| !accounts.activePlayers(Set.of(recipient)).contains(recipient)
					|| !discovery.canView(recipient, invite.inviterId())) return false;
			var linked = publication(invite.kind(), invite.publicationId(), false);
			var now = now();
			checkPending(invite, linked, now);
			checkEligibility(invite.gameId(), recipient, linked, invite.positionId(), now);
			return true;
		} catch (PublicationFailure unavailable) {
			return false;
		}
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	InteractionView getInteraction(UUID actor, UUID id) {
		var invite = visibleTo(actor, id);
		return invite.viewAt(now(), publication(invite.kind(), invite.publicationId(), false));
	}

	@Transactional
	AcceptedInteraction acceptInteraction(UUID actor, UUID id) {
		var reference = visibleTo(actor, id);
		if (!actor.equals(reference.recipientId())) throw forbidden();
		var active = lockPlayers(actor, reference.inviterId());
		var publication = publication(reference.kind(), reference.publicationId(), true);
		var now = now();
		var invite = requireVisible(actor, invitations.find(reference.kind(), id));
		checkPending(invite, publication, now);
		if (!active.contains(invite.inviterId()) || !discovery.canView(actor, invite.inviterId())) {
			throw conflict(invite.viewAt(now, publication));
		}
		var eligible = checkEligibility(invite.gameId(), actor, publication, invite.positionId(), now);
		var warnings = List.<String>of();
		FilledVacancy vacancy = null;
		if (publication != null) {
			vacancy = applications.occupyPosition(publication, eligible.positions(), eligible.position(), eligible.mode(), now);
		}
		if (invite.kind() == InvitationKind.RECURRING) {
			availabilities.closeRecruitmentOnAcceptance(invite.availabilityId(), now);
			warnings = rules.warnings(eligible.mode(), eligible.position(), eligible.profile());
		} else {
			availabilities.closeSpotOnAcceptance(actor, now);
		}
		invitations.transition(invite, InteractionStatus.ACCEPTED, null, now);
		invitations.closeForOtherAcceptance(invite, now);
		events.publishEvent(new ConnectionAccepted(id, now, Area.valueOf(invite.kind().availabilityKind.name()),
				invite.inviterId(), invite.recipientId(), vacancy));
		return new AcceptedInteraction(id, InteractionStatus.ACCEPTED, warnings);
	}

	@Transactional
	InteractionView declineInteraction(UUID actor, UUID id) {
		return finishPending(actor, id, InteractionStatus.DECLINED, "RECIPIENT_DECLINED");
	}

	@Transactional
	InteractionView cancelInteraction(UUID actor, UUID id) {
		return finishPending(actor, id, InteractionStatus.CANCELLED, "ACTOR_CANCELLED");
	}

	private InteractionView finishPending(UUID actor, UUID id, InteractionStatus outcome, String reason) {
		var reference = visibleTo(actor, id);
		UUID authorized = outcome == InteractionStatus.DECLINED ? reference.recipientId() : reference.inviterId();
		if (!actor.equals(authorized)) throw forbidden();
		UUID other = actor.equals(reference.recipientId()) ? reference.inviterId() : reference.recipientId();
		lockPlayers(actor, other);
		var publication = publication(reference.kind(), reference.publicationId(), true);
		var now = now();
		var invite = requireVisible(actor, invitations.find(reference.kind(), id));
		checkPending(invite, publication, now);
		invitations.transition(invite, outcome, reason, now);
		return invitations.find(invite.kind(), id).viewAt(now, publication);
	}

	private Set<UUID> lockPlayers(UUID actor, UUID other) {
		var active = accounts.lockActivePlayersForUpdate(actor, other);
		if (!active.contains(actor)) throw new PublicationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		return active;
	}

	private Availability findAvailability(AvailabilityKind kind, UUID id) {
		var availability = availabilities.find(kind, id);
		if (availability == null) throw AvailabilityService.availabilityNotFound();
		return availability;
	}

	private Invitation visibleTo(UUID actor, UUID id) {
		var invite = invitations.find(InvitationKind.SPOT, id);
		if (invite == null) invite = invitations.find(InvitationKind.RECURRING, id);
		return requireVisible(actor, invite);
	}

	private Invitation requireVisible(UUID actor, Invitation invite) {
		if (invite == null || !invite.includes(actor)) {
			throw new PublicationFailure(HttpStatus.NOT_FOUND, "INTERACTION_NOT_FOUND");
		}
		return invite;
	}

	private PublicationRow publication(InvitationKind kind, UUID id, boolean lock) {
		if (id == null) return null;
		var publication = publications.find(kind.publicationKind, id, lock);
		if (publication == null) throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		return publication;
	}

	private void checkPending(Invitation invite, PublicationRow publication, OffsetDateTime now) {
		var current = invite.viewAt(now, publication);
		if (current.status() == InteractionStatus.EXPIRED) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "INTERACTION_EXPIRED");
		}
		if (current.status() != InteractionStatus.PENDING) throw conflict(current);
	}

	private PositionEligibility checkEligibility(UUID gameId, UUID recipient, PublicationRow publication, UUID positionId,
			OffsetDateTime now) {
		if (publication == null) {
			if (games.game(gameId).isEmpty()) throw PublicationFailure.incompatible();
			return null;
		}
		if (!publication.gameId().equals(gameId)) throw PublicationFailure.invalid();
		var current = publication.effectiveAt(now);
		var positions = publications.positions(publication);
		var position = positions.stream().filter(candidate -> candidate.id().equals(positionId)).findFirst().orElse(null);
		if (current.status() != PublicationStatus.OPEN || position == null || position.open() <= 0) {
			throw PublicationFailure.slotUnavailable(current, positions);
		}
		var mode = catalog.activeMode(gameId, current.modeId());
		var profile = profiles.gamePreferences(recipient, gameId, current.modeId());
		if (mode == null || !rules.canApply(mode, position, profile)) {
			throw PublicationFailure.incompatible();
		}
		return new PositionEligibility(positions, position, mode, profile);
	}

	private PublicationFailure forbidden() {
		return new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
	}

	private PublicationFailure conflict(InteractionView invitation) {
		return new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT", Map.of("interactionId", invitation.id(),
				"status", invitation.status()));
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}

	private record PositionEligibility(List<PublicationPositionRow> positions, PublicationPositionRow position, Mode mode,
			GamePreferences profile) {}
}
