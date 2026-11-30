package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.MatchmakingProfiles;
import com.buddyup.api.catalog.MatchmakingCatalog;
import com.buddyup.api.catalog.MatchmakingCatalog.Mode;

@Service
class SpotPublicationService {
	private static final int LIFETIME_MINUTES = 20;
	private final SpotPublicationRepository repository;
	private final SpotInvitationRepository invitations;
	private final SpotPublicationRules rules;
	private final MatchmakingCatalog catalog;
	private final MatchmakingProfiles profiles;
	private final Clock clock;

	SpotPublicationService(SpotPublicationRepository repository, SpotInvitationRepository invitations,
			SpotPublicationRules rules, MatchmakingCatalog catalog, MatchmakingProfiles profiles, Clock clock) {
		this.repository = repository;
		this.invitations = invitations;
		this.rules = rules;
		this.catalog = catalog;
		this.profiles = profiles;
		this.clock = clock;
	}

	@Transactional
	PublicationView createPublication(UUID ownerId, CreatePublication request) {
		if (request.kind() != PublicationKind.SPOT_GROUP) throw PublicationFailure.invalid();
		var mode = activeMode(request.gameId(), request.modeId());
		var positions = rules.validate(mode, request.positions()).stream()
				.map(input -> new PublicationPositionRow(UUID.randomUUID(), input.roleId(), input.quantity(), 0,
						input.requirements())).toList();
		var id = UUID.randomUUID();
		var now = now();
		repository.expirePrevious(ownerId, mode, now);
		if (!repository.insert(id, ownerId, mode, now, now.plusMinutes(LIFETIME_MINUTES))) {
			throw new PublicationFailure(HttpStatus.CONFLICT, "PUBLICATION_LIMIT_REACHED");
		}
		savePositions(id, positions);
		return PublicationView.from(repository.find(id, false), positions);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	PublicationView getPublication(UUID id) {
		var publication = find(id, false).effectiveAt(now());
		return PublicationView.from(publication, repository.positions(id));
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
		var incoming = rules.validate(mode, request.positions());
		var unmatched = new ArrayList<>(repository.positions(id));
		var positions = replacePositions(publication, unmatched, incoming);
		for (var retired : unmatched) repository.retirePosition(retired.id());
		savePositions(id, positions);
		closeIncompatibleApplications(publication, mode, positions, now);
		repository.revise(id);
		return PublicationView.from(repository.find(id, false), positions);
	}

	@Transactional
	PublicationView closePublication(UUID id, UUID actorId) {
		var locked = lockOwned(id, actorId);
		var now = now();
		var publication = locked.effectiveAt(now);
		if (publication.status() == PublicationStatus.OPEN || publication.status() == PublicationStatus.FULL) {
			repository.close(id);
			repository.closePendingApplications(id, now);
			invitations.closeForPublication(id, now);
			publication = repository.find(id, false);
		} else if (!"AUTHOR_CLOSED".equals(publication.closeReason())) {
			throw PublicationFailure.conflict(publication);
		}
		return PublicationView.from(publication, repository.positions(id));
	}

	private void closeIncompatibleApplications(PublicationRow publication, Mode mode, List<PublicationPositionRow> positions,
			OffsetDateTime now) {
		for (var application : repository.pendingApplications(publication.id())) {
			var profile = profiles.gamePreferences(application.applicantId(), publication.gameId(), publication.modeId());
			boolean hasOption = positions.stream().anyMatch(position -> application.positionIds().contains(position.id())
					&& rules.canApply(mode, position, profile));
			if (!hasOption) repository.closeIncompatibleApplication(application.id(), now);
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

	private void savePositions(UUID publicationId, List<PublicationPositionRow> positions) {
		for (int index = 0; index < positions.size(); index++) repository.savePosition(publicationId, positions.get(index), index);
	}

	private PublicationRow lockOwned(UUID id, UUID ownerId) {
		var publication = find(id, true);
		if (!publication.ownerId().equals(ownerId)) throw new PublicationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		return publication;
	}

	private PublicationRow find(UUID id, boolean lock) {
		var publication = repository.find(id, lock);
		if (publication == null) throw new PublicationFailure(HttpStatus.NOT_FOUND, "PUBLICATION_NOT_FOUND");
		return publication;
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
