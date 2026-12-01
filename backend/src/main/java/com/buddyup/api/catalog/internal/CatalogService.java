package com.buddyup.api.catalog.internal;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.catalog.MatchmakingCatalog;

@Service
class CatalogService implements MatchmakingCatalog {
    private final CatalogRepository repository;
    private final Clock clock;
    private final EligibilityEvaluator eligibility;

    CatalogService(CatalogRepository repository, Clock clock, EligibilityEvaluator eligibility) {
        this.repository = repository;
        this.clock = clock;
        this.eligibility = eligibility;
    }

    CatalogPage<CatalogGame> games(int limit, String cursor) {
        return repository.games(validLimit(limit), CatalogCursor.parse(cursor));
    }

    CatalogPage<CatalogMode> modes(UUID gameId, int limit, String cursor) {
        if (repository.game(gameId) == null) throw CatalogFailure.gameNotFound();
        return repository.modes(gameId, validLimit(limit), CatalogCursor.parse(cursor));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    CatalogModeDetails modeDetails(UUID modeId) {
        var key = repository.mode(modeId);
        if (key == null) throw CatalogFailure.modeNotFound();
        return repository.details(key, LocalDate.now(clock));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    EligibilityResult eligibility(UUID modeId, EligibilityRequest request) {
        if (request == null || request.partySize() != null && request.partySize() < 1)
            throw CatalogFailure.invalidEligibility();
        return eligibility.evaluate(modeDetails(modeId), request);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForPublication() {
        repository.lockForPublication();
    }

    @Override
    public Mode activeMode(UUID gameId, UUID modeId) {
        var key = repository.mode(modeId);
        if (key == null || !key.mode().gameId().equals(gameId)) return null;

        return new Mode(key.sourceCatalog(), key.rawGameId(), key.rawId(), key.mode().teamSize(), key.mode().usesRoles(),
                repository.roles(key).stream()
                        .collect(Collectors.toMap(CatalogRole::id, role -> new Role(role.maxSlotsPerTeam()))),
                repository.platforms(key).stream().filter(platform -> platform.availability() != CatalogAvailability.UNAVAILABLE)
                        .map(CatalogPlatform::id).collect(Collectors.toSet()),
                repository.ranks(key).stream().map(CatalogRank::id).collect(Collectors.toSet()),
                repository.servers(key).stream().filter(CatalogServer::available).map(CatalogServer::id).collect(Collectors.toSet()));
    }

    private int validLimit(int limit) {
        if (limit < 1 || limit > 100) throw CatalogFailure.invalidPagination();
        return limit;
    }
}
