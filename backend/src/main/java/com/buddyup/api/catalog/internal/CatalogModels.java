package com.buddyup.api.catalog.internal;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

record CatalogGame(UUID id, String name, String slug, String coverUrl, String summary) {}

record CatalogMode(UUID id, UUID gameId, String name, String code, Integer teamSize, Integer teamCount,
        boolean usesRoles, boolean ranked) {}

record CatalogPlatform(UUID id, String name, String slug, String abbreviation, CatalogAvailability availability) {}

record CatalogRank(UUID id, String code, String name, String division, int sortOrder, BigDecimal minNumericRating) {}

record CatalogRole(UUID id, String code, String name, String description, Integer minSlotsPerTeam,
        Integer maxSlotsPerTeam) {}

record CatalogServer(UUID id, String code, String name, String regionCode, boolean available) {}

record CatalogCrossplay(UUID platformAId, UUID platformBId, boolean compatible) {}

record CatalogRule(String code, String value, String validationInput) {}

record CatalogModeDetails(CatalogMode mode, List<CatalogPlatform> platforms, List<CatalogRank> ranks,
        List<CatalogRole> roles, List<CatalogServer> servers, List<CatalogCrossplay> crossplay,
        List<CatalogRule> rules, List<Integer> partySizes) {}

record EligibilityRequest(UUID platformId, UUID peerPlatformId, UUID rankId, UUID roleId,
        UUID serverId, Integer partySize) {}

record EligibilityResult(EligibilityStatus status, boolean canProceed, List<String> reasons) {}

enum EligibilityStatus { ELIGIBLE, INCOMPATIBLE, UNVERIFIED }

record CatalogPage<T>(List<T> items, String nextCursor) {}

enum CatalogAvailability { AVAILABLE, UNAVAILABLE, UNKNOWN }
