package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.accounts.MatchmakingProfiles;
import com.buddyup.api.catalog.MatchmakingCatalog;
import com.buddyup.api.catalog.MatchmakingCatalog.Mode;
import com.buddyup.api.matchmaking.SpotActivityNoticeRequested;
import com.buddyup.api.matchmaking.SpotActivityNoticeRequested.Kind;

@Service
class SpotDepartureService {
	private static final PublicationKind SPOT = PublicationKind.SPOT_GROUP;
	private static final long REOPEN_ELIGIBILITY_MINUTES = 30;

	private final ApplicationRepository applications;
	private final InvitationRepository invitations;
	private final PublicationRepository publications;
	private final PublicationRules rules;
	private final ActivePlayers accounts;
	private final MatchmakingProfiles profiles;
	private final MatchmakingCatalog catalog;
	private final ApplicationEventPublisher events;
	private final EncounterLifecycle lifecycle;
	private final Clock clock;

	SpotDepartureService(ApplicationRepository applications, InvitationRepository invitations,
			PublicationRepository publications, PublicationRules rules, ActivePlayers accounts,
			MatchmakingProfiles profiles, MatchmakingCatalog catalog, ApplicationEventPublisher events,
			EncounterLifecycle lifecycle, Clock clock) {
		this.applications = applications;
		this.invitations = invitations;
		this.publications = publications;
		this.rules = rules;
		this.accounts = accounts;
		this.profiles = profiles;
		this.catalog = catalog;
		this.events = events;
		this.lifecycle = lifecycle;
		this.clock = clock;
	}

	@Transactional
	DepartureOutcome leaveAcceptedInteraction(UUID actor, UUID id) {
		return depart(actor, id, false);
	}

	@Transactional
	DepartureOutcome removeAcceptedParticipant(UUID actor, UUID id) {
		return depart(actor, id, true);
	}

	private DepartureOutcome depart(UUID actor, UUID id, boolean removed) {
		var reference = participation(id);
		if (!actor.equals(reference.ownerId()) && !actor.equals(reference.participantId())) {
			throw interactionNotFound();
		}
		if (!actor.equals(removed ? reference.ownerId() : reference.participantId())) {
			throw new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		}
		if (reference.publicationId() != null) catalog.lockForPublication();
		var active = accounts.lockActivePlayersForUpdate(reference.ownerId(), reference.participantId());
		if (!active.contains(actor)) throw new PublicationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		var publication = reference.publicationId() == null ? null : publications.find(SPOT, reference.publicationId(), true);
		var participation = participation(id);
		var now = clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
		if (participation.status() != InteractionStatus.ACCEPTED || participation.acceptedAt() == null
				|| publication != null && participation.positionId() == null) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT", Map.of("interactionId", id,
					"status", participation.status()));
		}
		String reason = removed ? "AUTHOR_REMOVED" : "PARTICIPANT_LEFT";
		if (participation.application() != null) {
			applications.finish(participation.application(), InteractionStatus.CLOSED, reason, now);
		} else {
			invitations.closeAccepted(participation.invitation(), reason, now);
		}
		var updated = publication == null ? null
				: releasePosition(publication, participation, active.contains(reference.ownerId()), now);
		if (removed) {
			events.publishEvent(new SpotActivityNoticeRequested(Kind.PARTICIPANT_REMOVED, participation.participantId(),
					id, reference.publicationId(), updated == null ? 0 : updated.revision(), now, null));
		}
		var interaction = participation.application() != null ? applications.find(SPOT, id).viewAt(updated, now)
				: invitations.find(InvitationKind.SPOT, id).viewAt(now, updated);
		boolean visible = updated != null && updated.visibility() == PublicationVisibility.VISIBLE
				&& active.contains(reference.ownerId());
		return new DepartureOutcome(interaction, visible ? PublicationView.from(updated, publications.positions(updated)) : null);
	}

	private PublicationRow releasePosition(PublicationRow publication, Participation participant, boolean ownerActive,
			OffsetDateTime now) {
		publications.releasePosition(publication, participant.positionId());
		var current = publication.effectiveAt(now);
		if (current.status() != PublicationStatus.FULL) {
			if (current.status() != publication.status()) {
				publications.expire(publication, now);
			}
			publications.revise(publication);
			return publications.find(SPOT, publication.id(), false);
		}

		var mode = ownerActive && !now.isAfter(participant.acceptedAt().plusMinutes(REOPEN_ELIGIBILITY_MINUTES))
				? catalog.activeMode(publication.gameId(), publication.modeId()) : null;
		if (mode == null || hasAnotherOpenPublication(publication, mode, now)) {
			publications.markExpired(current, now);
			return publications.find(SPOT, publication.id(), false);
		}

		var kind = EncounterLifecycle.Kind.SPOT_GROUP;
		var expiresAt = now.plus(kind.duration);
		var cycle = publications.reopen(publication, expiresAt);
		lifecycle.schedule(kind, publication.id(), cycle, expiresAt);
		var reopened = publications.find(SPOT, publication.id(), false);
		requestReconfirmation(reopened, mode, now);
		return reopened;
	}

	private boolean hasAnotherOpenPublication(PublicationRow publication, Mode mode, OffsetDateTime now) {
		publications.expirePrevious(SPOT, publication.ownerId(), mode, now);
		return publications.hasOpenPublication(SPOT, publication.ownerId(), mode);
	}

	private void requestReconfirmation(PublicationRow publication, Mode mode, OffsetDateTime now) {
		var candidates = applications.closedForFilledSlot(publication.id(), publication.ownerId());
		var actors = candidates.stream().map(PendingApplication::applicantId).collect(Collectors.toSet());
		var active = accounts.activePlayers(actors);
		if (active.isEmpty()) return;
		var preferences = profiles.gamePreferences(active, publication.gameId(), publication.modeId());
		var available = publications.positions(publication).stream().filter(position -> position.open() > 0).toList();
		var eligible = candidates.stream().filter(candidate -> active.contains(candidate.applicantId())
				&& available.stream().anyMatch(option -> candidate.positionIds().contains(option.id())
						&& rules.canApply(mode, option, preferences.get(candidate.applicantId())))).toList();
		applications.requireReconfirmation(eligible.stream().map(PendingApplication::id).toList(), publication.expiresAt());
		for (var candidate : eligible) {
			events.publishEvent(new SpotActivityNoticeRequested(Kind.APPLICATION_RECONFIRMATION_REQUIRED,
					candidate.applicantId(), candidate.id(), publication.id(), publication.revision(), now, publication.expiresAt()));
		}
	}

	private Participation participation(UUID id) {
		var application = applications.find(SPOT, id);
		if (application != null) {
			var publication = publications.find(SPOT, application.publicationId(), false);
			return new Participation(publication.ownerId(), application.applicantId(), application.publicationId(),
					application.acceptedPositionId(), application.status(), application.acceptedAt(), application, null);
		}
		var invitation = invitations.find(InvitationKind.SPOT, id);
		if (invitation == null) throw interactionNotFound();
		return new Participation(invitation.inviterId(), invitation.recipientId(), invitation.publicationId(),
				invitation.positionId(), invitation.status(), invitation.acceptedAt(), null, invitation);
	}

	private PublicationFailure interactionNotFound() {
		return new PublicationFailure(HttpStatus.NOT_FOUND, "INTERACTION_NOT_FOUND");
	}

	private record Participation(UUID ownerId, UUID participantId, UUID publicationId, UUID positionId,
			InteractionStatus status, OffsetDateTime acceptedAt, Application application, Invitation invitation) {}
}
