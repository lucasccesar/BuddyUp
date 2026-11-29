package com.buddyup.api.catalog.internal;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1")
class CatalogController {
    private final CatalogService catalog;

    CatalogController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/games")
    CatalogPage<CatalogGame> games(@RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) String cursor) {
        return catalog.games(limit, cursor);
    }

    @GetMapping("/games/{gameId}/modes")
    CatalogPage<CatalogMode> modes(@PathVariable UUID gameId, @RequestParam(defaultValue = "20") int limit,
            @RequestParam(required = false) String cursor) {
        return catalog.modes(gameId, limit, cursor);
    }

    @GetMapping("/modes/{modeId}")
    CatalogModeDetails modeDetails(@PathVariable UUID modeId) {
        return catalog.modeDetails(modeId);
    }

    @PostMapping("/modes/{modeId}/eligibility")
    EligibilityResult eligibility(@PathVariable UUID modeId, @RequestBody EligibilityRequest request) {
        return catalog.eligibility(modeId, request);
    }
}
