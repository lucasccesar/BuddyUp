package com.buddyup.api.catalog.internal;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class CatalogService {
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

    private int validLimit(int limit) {
        if (limit < 1 || limit > 100) throw CatalogFailure.invalidPagination();
        return limit;
    }
}
