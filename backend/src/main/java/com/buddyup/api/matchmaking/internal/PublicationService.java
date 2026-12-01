package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.accounts.MatchmakingProfiles;
import com.buddyup.api.catalog.MatchmakingCatalog;
import com.buddyup.api.catalog.MatchmakingCatalog.Mode;
import com.buddyup.api.matchmaking.FriendActivityOpened;
import com.buddyup.api.matchmaking.PublicationModeration;

@Service
class PublicationService implements PublicationModeration {
	private final PublicationRepository repository;
	private final DiscoveryRepository discovery;
	private final InvitationRepository invitations;
	private final PublicationRules rules;
	private final MatchmakingCatalog catalog;
	private final MatchmakingProfiles profiles;
	private final ActivePlayers accounts;
	private final EncounterLifecycle lifecycle;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	PublicationService(PublicationRepository repository, InvitationRepository invitations, PublicationRules rules,
			MatchmakingCatalog catalog, MatchmakingProfiles profiles, ActivePlayers accounts, DiscoveryRepository discovery,
			EncounterLifecycle lifecycle, ApplicationEventPublisher events, Clock clock) {
		this.repository = repository;
		this.discovery = discovery;
		this.invitations = invitations;
		this.rules = rules;
		this.catalog = catalog;
		this.profiles = profiles;
		this.accounts = accounts;
		this.lifecycle = lifecycle;
		this.events = events;
		this.clock = clock;
	}

	@Transactional
	PublicationView createPublication(UUID ownerId, CreatePublication request) {
		catalog.lockForPublication();
		var kind = request.kind();
		lockActiveOwner(ownerId);
		var mode = activeMode(request.gameId(), request.modeId());
		var positions = rules.validate(kind, mode, request.positions()).stream()
				.map(input -> new PublicationPositionRow(UUID.randomUUID(), input.roleId(), input.quantity(), 0,
						input.requirements())).toList();
		var id = UUID.randomUUID();
		var now = now();
		var lifecycleKind = EncounterLifecycle.Kind.valueOf(kind.name());
		var expiresAt = now.plus(lifecycleKind.duration);
		repository.expirePrevious(kind, ownerId, mode, now);
		if (!repository.insert(kind, id, ownerId, mode, now, expiresAt)) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "PUBLICATION_LIMIT_REACHED");
		}
		savePositions(kind, id, positions);
		lifecycle.schedule(lifecycleKind, id, 1, expiresAt);
		events.publishEvent(new FriendActivityOpened(ownerId, id, null, now, expiresAt));
		return PublicationView.from(repository.find(kind, id, false), positions);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	PublicationView getPublication(UUID viewer, UUID id) {
		return visiblePublication(viewer, find(id, false).effectiveAt(now()));
	}

	PublicationView lockReportablePublication(UUID viewer, UUID id) {
		return visiblePublication(viewer, find(id, true).effectiveAt(now()));
	}

	private PublicationView visiblePublication(UUID viewer, PublicationRow publication) {
		if (publication.visibility() != PublicationVisibility.VISIBLE || !discovery.canView(viewer, publication.ownerId())) {
			throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		}
		return PublicationView.from(publication, repository.positions(publication));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean withdrawPublication(UUID publicationId, boolean remove, OffsetDateTime now) {
		var publication = lookup(publicationId, true);
		if (publication == null) return false;
		var visibility = remove ? PublicationVisibility.REMOVED : PublicationVisibility.HIDDEN;
		if (publication.visibility() == visibility || publication.visibility() == PublicationVisibility.REMOVED) return false;
		var current = publication.effectiveAt(now);
		if (current.status() != publication.status()) repository.expire(publication, now);
		repository.withdraw(current, visibility, now);
		if (current.status() == PublicationStatus.OPEN || current.status() == PublicationStatus.FULL) {
			repository.closePendingApplications(current, now);
			invitations.closeForPublication(current, now);
		}
		return true;
	}

	@Transactional
	PublicationView updatePublication(UUID id, UUID actorId, UpdatePublication request) {
		var locked = lockOwned(id, actorId);
		var now = now();
		var publication = locked.effectiveAt(now);
		if (publication.status() != PublicationStatus.OPEN || publication.revision() != request.revision()) {
			throw PublicationFailure.conflict(publication);
		}
		var mode = activeMode(publication.gameId(), publication.modeId());
		var kind = publication.kind();
		var incoming = rules.validate(kind, mode, request.positions());
		var unmatched = new ArrayList<>(repository.positions(publication));
		var positions = replacePositions(publication, unmatched, incoming);
		for (var retired : unmatched) repository.retirePosition(kind, retired.id());
		savePositions(kind, id, positions);
		closeIncompatibleApplications(publication, mode, positions, now);
		repository.revise(publication);
		return PublicationView.from(repository.find(kind, id, false), positions);
	}

	@Transactional
	PublicationView closePublication(UUID id, UUID actorId) {
		var locked = lockOwned(id, actorId);
		var now = now();
		var publication = locked.effectiveAt(now);
		if (publication.status() == PublicationStatus.OPEN || publication.status() == PublicationStatus.FULL) {
			repository.close(publication, now);
			repository.closePendingApplications(publication, now);
			invitations.closeForPublication(publication, now);
			publication = repository.find(publication.kind(), id, false);
		} else if (!"AUTHOR_CLOSED".equals(publication.closeReason())) {
			throw PublicationFailure.conflict(publication);
		}
		return PublicationView.from(publication, repository.positions(publication));
	}

	@Transactional
	PublicationView renewPublication(UUID id, UUID actorId) {
		catalog.lockForPublication();
		lockActiveOwner(actorId);
		var publication = lockOwned(id, actorId).effectiveAt(now());
		if (publication.kind() != PublicationKind.RECURRING_RECRUITMENT || publication.status() != PublicationStatus.OPEN) {
			throw PublicationFailure.conflict(publication);
		}
		activeMode(publication.gameId(), publication.modeId());
		var kind = EncounterLifecycle.Kind.RECURRING_RECRUITMENT;
		var expiresAt = publication.expiresAt().plus(kind.duration);
		var cycle = repository.renew(publication, expiresAt);
		lifecycle.schedule(kind, id, cycle, expiresAt);
		return PublicationView.from(repository.find(publication.kind(), id, false), repository.positions(publication));
	}

	@Transactional
	PublicationView reopenRecruitmentPublication(UUID id, UUID actorId) {
		catalog.lockForPublication();
		lockActiveOwner(actorId);
		var locked = lockOwned(id, actorId);
		var now = now();
		var publication = locked.effectiveAt(now);
		if (publication.kind() != PublicationKind.RECURRING_RECRUITMENT
				|| publication.status() != PublicationStatus.EXPIRED && !"AUTHOR_CLOSED".equals(publication.closeReason())) {
			throw PublicationFailure.conflict(publication);
		}
		var positions = repository.positions(publication);
		if (positions.stream().noneMatch(position -> position.open() > 0)) throw PublicationFailure.conflict(publication);
		var mode = activeMode(publication.gameId(), publication.modeId());
		repository.expirePrevious(publication.kind(), actorId, mode, now);
		if (repository.hasOpenPublication(publication.kind(), actorId, mode)) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "PUBLICATION_LIMIT_REACHED");
		}
		var kind = EncounterLifecycle.Kind.RECURRING_RECRUITMENT;
		var expiresAt = now.plus(kind.duration);
		var cycle = repository.reopen(publication, expiresAt);
		lifecycle.schedule(kind, id, cycle, expiresAt);
		return PublicationView.from(repository.find(publication.kind(), id, false), positions);
	}

	private void closeIncompatibleApplications(PublicationRow publication, Mode mode, List<PublicationPositionRow> positions,
			OffsetDateTime now) {
		var pending = repository.pendingApplications(publication);
		var players = pending.stream().map(PendingApplication::applicantId).collect(Collectors.toSet());
		var preferences = profiles.gamePreferences(players, publication.gameId(), publication.modeId());
		for (var application : pending) {
			var profile = preferences.get(application.applicantId());
			boolean hasOption = positions.stream().anyMatch(position -> application.positionIds().contains(position.id())
					&& rules.canApply(mode, position, profile));
			if (!hasOption) repository.closeIncompatibleApplication(publication.kind(), application.id(), now);
		}
	}

	private List<PublicationPositionRow> replacePositions(PublicationRow publication,
			List<PublicationPositionRow> unmatched, List<PositionInput> incoming) {
		var matches = new PublicationPositionRow[incoming.size()];
		for (int index = 0; index < incoming.size(); index++) {
			matches[index] = takeMatch(unmatched, incoming.get(index), true);
		}
		List<PublicationPositionRow> replacements = new ArrayList<>(incoming.size());
		for (int index = 0; index < incoming.size(); index++) {
			var input = incoming.get(index);
			var existing = matches[index] != null ? matches[index] : takeMatch(unmatched, input, false);
			if (existing != null && existing.occupied() > input.quantity()) throw PublicationFailure.conflict(publication);
			replacements.add(new PublicationPositionRow(existing == null ? UUID.randomUUID() : existing.id(), input.roleId(),
					input.quantity(), existing == null ? 0 : existing.occupied(), input.requirements()));
		}
		if (unmatched.stream().anyMatch(position -> position.occupied() > 0)) throw PublicationFailure.conflict(publication);
		return replacements;
	}

	private PublicationPositionRow takeMatch(List<PublicationPositionRow> candidates, PositionInput input, boolean exact) {
		for (var iterator = candidates.iterator(); iterator.hasNext();) {
			var candidate = iterator.next();
			if (Objects.equals(candidate.roleId(), input.roleId())
					&& (!exact || candidate.requirements().equals(input.requirements()))) {
				iterator.remove();
				return candidate;
			}
		}
		return null;
	}

	private void savePositions(PublicationKind kind, UUID publicationId, List<PublicationPositionRow> positions) {
		for (int index = 0; index < positions.size(); index++) {
			repository.savePosition(kind, publicationId, positions.get(index), index);
		}
	}

	private PublicationRow lockOwned(UUID id, UUID ownerId) {
		var publication = find(id, true);
		if (publication.visibility() != PublicationVisibility.VISIBLE) {
			throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		}
		if (!publication.ownerId().equals(ownerId)) throw new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		return publication;
	}

	private PublicationRow find(UUID id, boolean lock) {
		var publication = lookup(id, lock);
		if (publication == null) throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		return publication;
	}

	private PublicationRow lookup(UUID id, boolean lock) {
		var publication = repository.find(PublicationKind.SPOT_GROUP, id, lock);
		return publication == null ? repository.find(PublicationKind.RECURRING_RECRUITMENT, id, lock) : publication;
	}

	private void lockActiveOwner(UUID ownerId) {
		if (!accounts.lockActivePlayersForUpdate(ownerId, ownerId).contains(ownerId)) {
			throw new PublicationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		}
	}

	private Mode activeMode(UUID gameId, UUID modeId) {
		var mode = catalog.activeMode(gameId, modeId);
		if (mode == null) throw PublicationFailure.incompatible();
		return mode;
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}
}
