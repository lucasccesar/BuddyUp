package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.accounts.MatchmakingProfiles;
import com.buddyup.api.accounts.MatchmakingProfiles.GamePreferences;
import com.buddyup.api.catalog.MatchmakingCatalog;
import com.buddyup.api.catalog.MatchmakingCatalog.Mode;
import com.buddyup.api.matchmaking.ConnectionAccepted;
import com.buddyup.api.matchmaking.ConnectionAccepted.Area;
import com.buddyup.api.matchmaking.ConnectionAccepted.FilledVacancy;
import com.buddyup.api.social.PlayerBlocks;

@Service
class ApplicationService {
	private final ApplicationRepository applications;
	private final PublicationRepository publications;
	private final PublicationRules rules;
	private final ActivePlayers accounts;
	private final MatchmakingProfiles profiles;
	private final MatchmakingCatalog catalog;
	private final ApplicationEventPublisher events;
	private final PlayerBlocks blocks;
	private final Clock clock;

	ApplicationService(ApplicationRepository applications, PublicationRepository publications,
			PublicationRules rules, ActivePlayers accounts, MatchmakingProfiles profiles, MatchmakingCatalog catalog,
			ApplicationEventPublisher events, PlayerBlocks blocks, Clock clock) {
		this.applications = applications;
		this.publications = publications;
		this.rules = rules;
		this.accounts = accounts;
		this.profiles = profiles;
		this.catalog = catalog;
		this.events = events;
		this.blocks = blocks;
		this.clock = clock;
	}

	@Transactional
	InteractionView applyToPublication(UUID actor, UUID publicationId, ApplicationRequest request) {
		var requested = new HashSet<>(request.positionIds());
		if (requested.size() != request.positionIds().size()) throw PublicationFailure.invalid();
		var reference = publications.find(PublicationKind.SPOT_GROUP, publicationId, false);
		if (reference == null) reference = publication(PublicationKind.RECURRING_RECRUITMENT, publicationId, false);
		if (reference.ownerId().equals(actor)) throw forbidden();
		lockParticipants(actor, reference.ownerId(), true);
		if (blocks.blockedBetween(actor, reference.ownerId())) {
			throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		}
		var locked = publication(reference.kind(), publicationId, true);
		var now = now();
		var current = locked.effectiveAt(now);
		var positions = publications.positions(current);
		var options = positions.stream().filter(position -> requested.contains(position.id())).toList();
		if (options.size() != requested.size()) throw PublicationFailure.invalid();
		if (current.status() != PublicationStatus.OPEN || options.stream().noneMatch(position -> position.open() > 0)) {
			throw PublicationFailure.slotUnavailable(current, positions);
		}
		var mode = catalog.activeMode(current.gameId(), current.modeId());
		var profile = profiles.gamePreferences(actor, current.gameId(), current.modeId());
		if (mode == null || options.stream().noneMatch(position -> rules.canApply(mode, position, profile))) {
			throw PublicationFailure.incompatible();
		}
		var id = UUID.randomUUID();
		if (!applications.insert(id, current, actor, request.positionIds(), now)) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT");
		}
		return application(id).viewAt(current, now);
	}

	boolean hasApplication(UUID id) {
		return applications.exists(id);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	InteractionView getInteraction(UUID actor, UUID id) {
		var app = application(id);
		var publication = publication(app.kind(), app.publicationId(), false);
		requireVisible(actor, app, publication);
		return app.viewAt(publication, now());
	}

	@Transactional(noRollbackFor = ApplicationRequirementsChanged.class)
	AcceptedInteraction acceptInteraction(UUID actor, UUID id) {
		var reference = application(id);
		var original = publication(reference.kind(), reference.publicationId(), false);
		requireVisible(actor, reference, original);
		if (!actor.equals(original.ownerId())) throw forbidden();
		lockParticipants(actor, reference.applicantId(), true);
		var locked = publication(reference.kind(), reference.publicationId(), true);
		var now = now();
		var current = locked.effectiveAt(now);
		var app = application(reference.kind(), id);
		var positions = publications.positions(current);
		if ("SLOT_FILLED".equals(app.closeReason())) throw PublicationFailure.slotUnavailable(current, positions);
		requireStatus(app, current, now, InteractionStatus.PENDING);
		requireUnblocked(actor, app.applicantId());
		var eligible = eligiblePosition(current, app, positions, now);
		applications.accept(app, eligible.position().id(), now);
		var vacancy = occupyPosition(current, positions, eligible.position(), eligible.mode(), now);
		events.publishEvent(new ConnectionAccepted(id, now, Area.valueOf(current.kind().name()), app.applicantId(),
				current.ownerId(), vacancy));
		return new AcceptedInteraction(id, InteractionStatus.ACCEPTED,
				rules.warnings(eligible.mode(), eligible.position(), eligible.profile()));
	}

	@Transactional(noRollbackFor = ApplicationRequirementsChanged.class)
	InteractionView reconfirmApplication(UUID actor, UUID id) {
		var reference = application(PublicationKind.SPOT_GROUP, id);
		var original = publication(reference.kind(), reference.publicationId(), false);
		requireVisible(actor, reference, original);
		if (!actor.equals(reference.applicantId())) throw forbidden();
		lockParticipants(actor, original.ownerId(), true);
		var locked = publication(reference.kind(), reference.publicationId(), true);
		var now = now();
		var current = locked.effectiveAt(now);
		var app = application(reference.kind(), id);
		requireStatus(app, current, now, InteractionStatus.RECONFIRMATION_REQUIRED);
		requireUnblocked(actor, current.ownerId());
		eligiblePosition(current, app, publications.positions(current), now);
		applications.reconfirm(id);
		return application(reference.kind(), id).viewAt(current, now);
	}

	private EligiblePosition eligiblePosition(PublicationRow current, Application app, List<PublicationPositionRow> positions,
			OffsetDateTime now) {
		var requested = new HashSet<>(app.positionIds());
		var open = positions.stream().filter(position -> position.open() > 0 && requested.contains(position.id())).toList();
		if (current.status() != PublicationStatus.OPEN || open.isEmpty()) {
			throw PublicationFailure.slotUnavailable(current, positions);
		}
		var mode = catalog.activeMode(current.gameId(), current.modeId());
		var profile = profiles.gamePreferences(app.applicantId(), current.gameId(), current.modeId());
		var position = mode == null ? null : open.stream().filter(option -> rules.canApply(mode, option, profile))
				.findFirst().orElse(null);
		if (position == null) {
			applications.finish(app, InteractionStatus.CLOSED, "REQUIREMENTS_CHANGED", now);
			throw new ApplicationRequirementsChanged();
		}
		return new EligiblePosition(position, mode, profile);
	}

	FilledVacancy occupyPosition(PublicationRow publication, List<PublicationPositionRow> positions, PublicationPositionRow position,
			Mode mode, OffsetDateTime now) {
		publications.occupyPosition(publication, position.id(), now);
		if (position.open() == 1) closeApplicationsWithoutAlternatives(publication, positions, position.id(), mode, now);
		return new FilledVacancy(position.id(), position.occupied() + 1);
	}

	private void closeApplicationsWithoutAlternatives(PublicationRow publication, List<PublicationPositionRow> positions,
			UUID filled, Mode mode, OffsetDateTime now) {
		var alternatives = positions.stream().filter(position -> !filled.equals(position.id()) && position.open() > 0).toList();
		if (alternatives.isEmpty()) return;
		var affected = publications.pendingApplications(publication).stream()
				.filter(application -> application.positionIds().contains(filled)).toList();
		var players = affected.stream().map(PendingApplication::applicantId).collect(Collectors.toSet());
		var preferences = profiles.gamePreferences(players, publication.gameId(), publication.modeId());
		var closed = affected.stream().filter(application -> alternatives.stream().noneMatch(option ->
				application.positionIds().contains(option.id()) && rules.canApply(mode, option, preferences.get(application.applicantId()))))
				.map(PendingApplication::id).toList();
		applications.closeApplicationsForFilledSlot(publication.kind(), closed, now);
	}

	@Transactional
	InteractionView declineInteraction(UUID actor, UUID id) {
		return finishPending(actor, id, InteractionStatus.DECLINED, "RECIPIENT_DECLINED");
	}

	@Transactional
	InteractionView cancelInteraction(UUID actor, UUID id) {
		return finishPending(actor, id, InteractionStatus.CANCELLED, "ACTOR_CANCELLED");
	}

	private InteractionView finishPending(UUID actor, UUID id, InteractionStatus status, String reason) {
		var reference = application(id);
		var original = publication(reference.kind(), reference.publicationId(), false);
		requireVisible(actor, reference, original);
		UUID authorized = status == InteractionStatus.DECLINED ? original.ownerId() : reference.applicantId();
		if (!actor.equals(authorized)) throw forbidden();
		lockParticipants(actor, actor.equals(original.ownerId()) ? reference.applicantId() : original.ownerId(), false);
		var current = publication(reference.kind(), reference.publicationId(), true);
		var now = now();
		var app = application(reference.kind(), id);
		requireStatus(app, current, now, InteractionStatus.PENDING);
		applications.finish(app, status, reason, now);
		return application(reference.kind(), id).viewAt(current, now);
	}

	private void requireStatus(Application app, PublicationRow publication, OffsetDateTime now, InteractionStatus expected) {
		var status = app.viewAt(publication, now).status();
		if (status == InteractionStatus.EXPIRED) throw new PublicationFailure(HttpStatus.CONFLICT, "INTERACTION_EXPIRED");
		if (status != expected) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT", Map.of("interactionId", app.id(), "status", status));
		}
	}

	private void requireVisible(UUID actor, Application app, PublicationRow publication) {
		if (!app.applicantId().equals(actor) && !publication.ownerId().equals(actor)) throw interactionNotFound();
	}

	private Application application(UUID id) {
		var app = applications.find(id);
		if (app == null) throw interactionNotFound();
		return app;
	}

	private Application application(PublicationKind kind, UUID id) {
		var app = applications.find(kind, id);
		if (app == null) throw interactionNotFound();
		return app;
	}

	private PublicationRow publication(PublicationKind kind, UUID id, boolean lock) {
		var publication = publications.find(kind, id, lock);
		if (publication == null) throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		return publication;
	}

	private void lockParticipants(UUID actor, UUID other, boolean requireOther) {
		var active = accounts.lockActivePlayers(actor, other);
		if (!active.contains(actor)) throw new PublicationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		if (requireOther && !active.contains(other)) throw new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT");
	}

	private void requireUnblocked(UUID actor, UUID other) {
		if (blocks.blockedBetween(actor, other)) throw new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT");
	}

	private PublicationFailure forbidden() {
		return new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
	}

	private PublicationFailure interactionNotFound() {
		return new PublicationFailure(HttpStatus.NOT_FOUND, "INTERACTION_NOT_FOUND");
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}

	private record EligiblePosition(PublicationPositionRow position, Mode mode, GamePreferences profile) {}

	private static final class ApplicationRequirementsChanged extends PublicationFailure {
		ApplicationRequirementsChanged() {
			super(HttpStatus.UNPROCESSABLE_CONTENT, "INCOMPATIBLE_REQUIREMENTS",
					Map.of("status", InteractionStatus.CLOSED, "closeReason", "REQUIREMENTS_CHANGED"));
		}
	}
}
