package com.buddyup.api.catalog.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

@Component
class EligibilityEvaluator {
    EligibilityResult evaluate(CatalogModeDetails details, EligibilityRequest request) {
        List<String> incompatible = new ArrayList<>();
        List<String> unverified = new ArrayList<>();

        checkPlatform(details, request.platformId(), "PLATFORM", incompatible, unverified);
        if (request.peerPlatformId() != null) {
            checkPlatform(details, request.peerPlatformId(), "PEER_PLATFORM", incompatible, unverified);
            if (request.platformId() == null) {
                unverified.add("CROSSPLAY_NOT_VERIFIED");
            } else if (!request.platformId().equals(request.peerPlatformId())) {
                details.crossplay().stream()
                        .filter(pair -> matches(pair, request.platformId(), request.peerPlatformId()))
                        .findFirst()
                        .ifPresentOrElse(pair -> {
                            if (!pair.compatible()) incompatible.add("CROSSPLAY_INCOMPATIBLE");
                        }, () -> unverified.add("CROSSPLAY_NOT_VERIFIED"));
            }
        }

        if (details.mode().ranked()) {
            if (request.rankId() == null) unverified.add("RANK_NOT_PROVIDED");
            else if (details.ranks().isEmpty()) unverified.add("RANK_NOT_VERIFIED");
            else if (details.ranks().stream().noneMatch(rank -> rank.id().equals(request.rankId())))
                incompatible.add("RANK_INCOMPATIBLE");
        }

        if (details.mode().usesRoles()) {
            if (details.roles().isEmpty()) unverified.add("ROLE_NOT_VERIFIED");
            else if (request.roleId() == null) unverified.add("ROLE_NOT_PROVIDED");
            else if (details.roles().stream().noneMatch(role -> role.id().equals(request.roleId())))
                incompatible.add("ROLE_INCOMPATIBLE");
        }

        if (!details.servers().isEmpty()) {
            if (request.serverId() == null) unverified.add("SERVER_NOT_PROVIDED");
            else details.servers().stream().filter(server -> server.id().equals(request.serverId()))
                    .findFirst().ifPresentOrElse(server -> {
                        if (!server.available()) incompatible.add("SERVER_UNAVAILABLE");
                    }, () -> incompatible.add("SERVER_INCOMPATIBLE"));
        }

        if (!details.partySizes().isEmpty()) {
            if (request.partySize() == null) unverified.add("PARTY_SIZE_NOT_PROVIDED");
            else if (!details.partySizes().contains(request.partySize())) incompatible.add("PARTY_SIZE_INCOMPATIBLE");
        }

        if (!details.rules().isEmpty()) unverified.add("RULE_REQUIRES_VERIFICATION");

        if (!incompatible.isEmpty()) return new EligibilityResult(EligibilityStatus.INCOMPATIBLE, false, incompatible);
        if (!unverified.isEmpty()) return new EligibilityResult(EligibilityStatus.UNVERIFIED, true, unverified);
        return new EligibilityResult(EligibilityStatus.ELIGIBLE, true, List.of());
    }

    private void checkPlatform(CatalogModeDetails details, UUID id, String prefix,
            List<String> incompatible, List<String> unverified) {
        if (id == null) {
            unverified.add(prefix + "_NOT_PROVIDED");
            return;
        }
        details.platforms().stream().filter(platform -> platform.id().equals(id))
                .findFirst().ifPresentOrElse(platform -> {
                    switch (platform.availability()) {
                        case AVAILABLE -> { }
                        case UNAVAILABLE -> incompatible.add(prefix + "_UNAVAILABLE");
                        case UNKNOWN -> unverified.add(prefix + "_NOT_VERIFIED");
                    }
                }, () -> incompatible.add(prefix + "_INCOMPATIBLE"));
    }

    private boolean matches(CatalogCrossplay pair, UUID first, UUID second) {
        return pair.platformAId().equals(first) && pair.platformBId().equals(second)
                || pair.platformAId().equals(second) && pair.platformBId().equals(first);
    }
}
