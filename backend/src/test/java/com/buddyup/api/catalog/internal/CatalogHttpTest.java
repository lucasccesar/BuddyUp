package com.buddyup.api.catalog.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CatalogHttpTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    private String source;
    private UUID gameId;
    private UUID activeModeId;
    private UUID inactiveModeId;
    private UUID availablePlatformId;
    private UUID unavailablePlatformId;

    @BeforeEach
    void seed() {
        source = "test-" + UUID.randomUUID();
        UUID rawGameId = UUID.randomUUID();
        UUID rawActiveModeId = UUID.randomUUID();
        UUID rawInactiveModeId = UUID.randomUUID();
        UUID rawAvailablePlatformId = UUID.randomUUID();
        UUID rawUnavailablePlatformId = UUID.randomUUID();
        UUID rankSetId = UUID.randomUUID();

        jdbc.update("""
                insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
                values (?, ?, 'Test Game', 'test-game', true)
                """, source, rawGameId);
        jdbc.update("""
                insert into buddyup.catalog_rank_sets (source_catalog, id, game_id, name, code, is_active)
                values (?, ?, ?, 'Competitive', 'competitive', true)
                """, source, rankSetId, rawGameId);
        jdbc.update("""
                insert into buddyup.catalog_ranks
                (source_catalog, id, rank_set_id, code, name, sort_order, is_active)
                values (?, ?, ?, 'gold', 'Gold', 1, true)
                """, source, UUID.randomUUID(), rankSetId);
        jdbc.update("""
                insert into buddyup.catalog_game_modes
                (source_catalog, id, game_id, rank_set_id, name, code, uses_roles, is_ranked, is_active)
                values (?, ?, ?, ?, 'Ranked', 'ranked', false, true, true)
                """, source, rawActiveModeId, rawGameId, rankSetId);
        jdbc.update("""
                insert into buddyup.catalog_game_modes
                (source_catalog, id, game_id, name, code, uses_roles, is_ranked, is_active)
                values (?, ?, ?, 'Retired', 'retired', false, false, false)
                """, source, rawInactiveModeId, rawGameId);
        seedPlatform(rawGameId, rawActiveModeId, rawAvailablePlatformId, "PC", true);
        seedPlatform(rawGameId, rawActiveModeId, rawUnavailablePlatformId, "Console", false);

        gameId = publicId("games", rawGameId);
        activeModeId = publicId("game_modes", rawActiveModeId);
        inactiveModeId = publicId("game_modes", rawInactiveModeId);
        availablePlatformId = publicId("platforms", rawAvailablePlatformId);
        unavailablePlatformId = publicId("platforms", rawUnavailablePlatformId);
    }

    @Test
    @DisplayName("[modes] Should Exclude Inactive Mode - When Listing Game Modes")
    void shouldExcludeInactiveModeWhenListingGameModes() throws Exception {
        var response = get("/v1/games/" + gameId + "/modes");
        assertThat(response.statusCode()).isEqualTo(200);
        var items = json.readTree(response.body()).path("items");
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).path("id").asText()).isEqualTo(activeModeId.toString());
        var inactive = get("/v1/modes/" + inactiveModeId);
        assertThat(inactive.statusCode()).isEqualTo(404);
        assertThat(json.readTree(inactive.body()).path("code").asText()).isEqualTo("MODE_NOT_FOUND");
    }

    @Test
    @DisplayName("[eligibility] Should Block - When Platform Is Unavailable")
    void shouldBlockWhenPlatformIsUnavailable() throws Exception {
        var response = post("/v1/modes/" + activeModeId + "/eligibility",
                Map.of("platformId", unavailablePlatformId.toString()));
        assertThat(response.statusCode()).isEqualTo(200);
        var result = json.readTree(response.body());
        assertThat(result.path("status").asText()).isEqualTo("INCOMPATIBLE");
        assertThat(result.path("canProceed").asBoolean()).isFalse();
        assertThat(result.path("reasons").get(0).asText()).isEqualTo("PLATFORM_UNAVAILABLE");
    }

    @Test
    @DisplayName("[eligibility] Should Allow With Warning - When Rank Is Missing")
    void shouldAllowWithWarningWhenRankIsMissing() throws Exception {
        var response = post("/v1/modes/" + activeModeId + "/eligibility",
                Map.of("platformId", availablePlatformId.toString()));
        assertThat(response.statusCode()).isEqualTo(200);
        var result = json.readTree(response.body());
        assertThat(result.path("status").asText()).isEqualTo("UNVERIFIED");
        assertThat(result.path("canProceed").asBoolean()).isTrue();
        assertThat(result.path("reasons").get(0).asText()).isEqualTo("RANK_NOT_PROVIDED");
    }

    @Test
    @DisplayName("[games] Should Return Catalog Data - When Requesting Public API")
    void shouldReturnCatalogDataWhenRequestingPublicApi() throws Exception {
        var games = get("/v1/games?limit=100");
        assertThat(games.statusCode()).isEqualTo(200);
        assertThat(games.headers().firstValue("Content-Type").orElse("")).contains("application/json");
        assertThat(games.body()).contains(gameId.toString());
        var details = get("/v1/modes/" + activeModeId);
        assertThat(details.statusCode()).isEqualTo(200);
        var body = json.readTree(details.body());
        assertThat(body.path("mode").path("gameId").asText()).isEqualTo(gameId.toString());
        assertThat(body.path("platforms").size()).isEqualTo(2);
        assertThat(body.path("ranks").size()).isEqualTo(1);
        assertThat(details.body()).doesNotContain(source);
        var invalid = get("/v1/games?limit=101");
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(json.readTree(invalid.body()).path("code").asText()).isEqualTo("INVALID_PAGINATION");
    }

    private void seedPlatform(UUID rawGameId, UUID rawModeId, UUID rawPlatformId, String name,
            boolean available) {
        jdbc.update("""
                insert into buddyup.catalog_platforms (source_catalog, id, name, slug, abbreviation)
                values (?, ?, ?, ?, ?)
                """, source, rawPlatformId, name, name.toLowerCase(), name);
        jdbc.update("""
                insert into buddyup.catalog_game_platforms (source_catalog, game_id, platform_id, is_enabled)
                values (?, ?, ?, true)
                """, source, rawGameId, rawPlatformId);
        jdbc.update("""
                insert into buddyup.catalog_mode_platforms
                (source_catalog, mode_id, platform_id, is_available, game_id)
                values (?, ?, ?, ?, ?)
                """, source, rawModeId, rawPlatformId, available, rawGameId);
    }

    private UUID publicId(String type, UUID rawId) {
        return jdbc.queryForObject("select md5(jsonb_build_array(?, ?, ?)::text)::uuid",
                UUID.class, type, source, rawId);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(url(path)).timeout(Duration.ofSeconds(10))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, Object body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(url(path)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private URI url(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
