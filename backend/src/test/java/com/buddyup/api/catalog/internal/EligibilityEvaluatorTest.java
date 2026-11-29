package com.buddyup.api.catalog.internal;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EligibilityEvaluatorTest {
    private final EligibilityEvaluator evaluator = new EligibilityEvaluator();
    private final UUID modeId = UUID.randomUUID();
    private final UUID gameId = UUID.randomUUID();
    private final UUID platformId = UUID.randomUUID();
    private final UUID rankId = UUID.randomUUID();

    @Test
    @DisplayName("[evaluate] Should Allow With Warning - When Rank Is Missing")
    void shouldAllowWithWarningWhenRankIsMissing() {
        EligibilityResult result = evaluator.evaluate(details(true, CatalogAvailability.AVAILABLE),
                new EligibilityRequest(platformId, null, null, null, null, null));
        assertThat(result.status()).isEqualTo(EligibilityStatus.UNVERIFIED);
        assertThat(result.canProceed()).isTrue();
        assertThat(result.reasons()).containsExactly("RANK_NOT_PROVIDED");
    }

    @Test
    @DisplayName("[evaluate] Should Block - When Platform Is Explicitly Unavailable")
    void shouldBlockWhenPlatformIsExplicitlyUnavailable() {
        EligibilityResult result = evaluator.evaluate(details(false, CatalogAvailability.UNAVAILABLE),
                new EligibilityRequest(platformId, null, null, null, null, null));
        assertThat(result.status()).isEqualTo(EligibilityStatus.INCOMPATIBLE);
        assertThat(result.canProceed()).isFalse();
        assertThat(result.reasons()).containsExactly("PLATFORM_UNAVAILABLE");
    }

    @Test
    @DisplayName("[evaluate] Should Allow With Warning - When Platform Availability Is Unknown")
    void shouldAllowWithWarningWhenPlatformAvailabilityIsUnknown() {
        EligibilityResult result = evaluator.evaluate(details(false, CatalogAvailability.UNKNOWN),
                new EligibilityRequest(platformId, null, null, null, null, null));
        assertThat(result.status()).isEqualTo(EligibilityStatus.UNVERIFIED);
        assertThat(result.reasons()).containsExactly("PLATFORM_NOT_VERIFIED");
    }

    @Test
    @DisplayName("[evaluate] Should Reject Rank - When It Does Not Belong To Mode")
    void shouldRejectRankWhenItDoesNotBelongToMode() {
        EligibilityResult result = evaluator.evaluate(details(true, CatalogAvailability.AVAILABLE),
                new EligibilityRequest(platformId, null, UUID.randomUUID(), null, null, null));
        assertThat(result.status()).isEqualTo(EligibilityStatus.INCOMPATIBLE);
        assertThat(result.reasons()).containsExactly("RANK_INCOMPATIBLE");
    }

    @Test
    @DisplayName("[evaluate] Should Allow With Warning - When Free Text Rule Requires Review")
    void shouldAllowWithWarningWhenFreeTextRuleRequiresReview() {
        var base = details(false, CatalogAvailability.AVAILABLE);
        var withRule = new CatalogModeDetails(base.mode(), base.platforms(), base.ranks(), base.roles(),
                base.servers(), base.crossplay(), List.of(new CatalogRule("queue", "manual restriction", "none")),
                base.partySizes());
        EligibilityResult result = evaluator.evaluate(withRule,
                new EligibilityRequest(platformId, null, null, null, null, null));
        assertThat(result.status()).isEqualTo(EligibilityStatus.UNVERIFIED);
        assertThat(result.reasons()).containsExactly("RULE_REQUIRES_VERIFICATION");
    }

    @Test
    @DisplayName("[evaluate] Should Block - When Crossplay Is Explicitly Incompatible")
    void shouldBlockWhenCrossplayIsExplicitlyIncompatible() {
        UUID peer = UUID.randomUUID();
        var base = details(false, CatalogAvailability.AVAILABLE);
        var withPeer = new CatalogModeDetails(base.mode(),
                List.of(base.platforms().getFirst(), new CatalogPlatform(peer, "Console", "console", "C",
                        CatalogAvailability.AVAILABLE)),
                base.ranks(), base.roles(), base.servers(),
                List.of(new CatalogCrossplay(platformId, peer, false)), base.rules(), base.partySizes());
        EligibilityResult result = evaluator.evaluate(withPeer,
                new EligibilityRequest(platformId, peer, null, null, null, null));
        assertThat(result.status()).isEqualTo(EligibilityStatus.INCOMPATIBLE);
        assertThat(result.reasons()).containsExactly("CROSSPLAY_INCOMPATIBLE");
    }

    @Test
    @DisplayName("[evaluate] Should Allow With Warning - When Role Server And Party Size Are Missing")
    void shouldAllowWithWarningWhenRoleServerAndPartySizeAreMissing() {
        var details = teamDetails(UUID.randomUUID(), true);
        EligibilityResult result = evaluator.evaluate(details,
                new EligibilityRequest(platformId, null, null, null, null, null));
        assertThat(result.status()).isEqualTo(EligibilityStatus.UNVERIFIED);
        assertThat(result.canProceed()).isTrue();
        assertThat(result.reasons()).containsExactly("ROLE_NOT_PROVIDED", "SERVER_NOT_PROVIDED",
                "PARTY_SIZE_NOT_PROVIDED");
    }

    @Test
    @DisplayName("[evaluate] Should Block - When Role Server And Party Size Are Incompatible")
    void shouldBlockWhenRoleServerAndPartySizeAreIncompatible() {
        UUID serverId = UUID.randomUUID();
        var details = teamDetails(serverId, false);
        EligibilityResult result = evaluator.evaluate(details,
                new EligibilityRequest(platformId, null, null, UUID.randomUUID(), serverId, 3));
        assertThat(result.status()).isEqualTo(EligibilityStatus.INCOMPATIBLE);
        assertThat(result.canProceed()).isFalse();
        assertThat(result.reasons()).containsExactly("ROLE_INCOMPATIBLE", "SERVER_UNAVAILABLE",
                "PARTY_SIZE_INCOMPATIBLE");
    }

    private CatalogModeDetails teamDetails(UUID serverId, boolean available) {
        var base = details(false, CatalogAvailability.AVAILABLE);
        return new CatalogModeDetails(new CatalogMode(modeId, gameId, "Mode", "mode", 2, 1, true, false),
                base.platforms(), base.ranks(),
                List.of(new CatalogRole(UUID.randomUUID(), "support", "Support", null, null, null)),
                List.of(new CatalogServer(serverId, "sa", "SA", "SA", available)),
                List.of(), List.of(), List.of(2));
    }

    private CatalogModeDetails details(boolean ranked, CatalogAvailability availability) {
        return new CatalogModeDetails(new CatalogMode(modeId, gameId, "Mode", "mode", null, null, false, ranked),
                List.of(new CatalogPlatform(platformId, "PC", "pc", "PC", availability)),
                List.of(new CatalogRank(rankId, "gold", "Gold", null, 1, null)),
                List.of(), List.of(), List.of(), List.of(), List.of());
    }
}
