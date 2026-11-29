package com.buddyup.api.catalog.internal;

import org.springframework.http.HttpStatus;

class CatalogFailure extends RuntimeException {
    final HttpStatus status;
    final String code;

    private CatalogFailure(HttpStatus status, String code) {
        this.status = status;
        this.code = code;
    }

    static CatalogFailure invalidPagination() {
        return new CatalogFailure(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION");
    }

    static CatalogFailure gameNotFound() {
        return new CatalogFailure(HttpStatus.NOT_FOUND, "GAME_NOT_FOUND");
    }

    static CatalogFailure modeNotFound() {
        return new CatalogFailure(HttpStatus.NOT_FOUND, "MODE_NOT_FOUND");
    }

    static CatalogFailure invalidEligibility() {
        return new CatalogFailure(HttpStatus.BAD_REQUEST, "INVALID_ELIGIBILITY");
    }
}
