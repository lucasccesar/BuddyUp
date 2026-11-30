package com.buddyup.api.matchmaking.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-registration-key-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test"})
class SpotPublicationHttpTest {
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String PASSWORD = "publication-test-password";
	private static final Instant START = Instant.parse("2026-11-30T15:00:00Z");

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired PublicationClock clock;

	private final HttpClient http = HttpClient.newHttpClient();
	private UUID owner;
	private String ownerToken;
	private String source;
	private UUID game;
	private UUID casual;
	private UUID ranked;
	private UUID support;
	private UUID damage;
	private UUID pc;
	private UUID console;
	private UUID gold;
	private UUID silver;

	@BeforeEach
	void seed() throws Exception {
		clock.instant = START;
		owner = account();
		ownerToken = token(owner);
		source = "spot-test-" + UUID.randomUUID();
		game = UUID.randomUUID();
		casual = UUID.randomUUID();
		ranked = UUID.randomUUID();
		UUID rankSet = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Spot Game', 'spot-game', true)
				""", source, game);
		jdbc.update("""
				insert into buddyup.catalog_rank_sets (source_catalog, id, game_id, name, code, is_active)
				values (?, ?, ?, 'Competitive', 'competitive', true)
				""", source, rankSet, game);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, rank_set_id, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, null, false, false, true),
				       (?, ?, ?, 'Ranked', 'ranked', 5, ?, true, true, true)
				""", source, casual, game, source, ranked, game, rankSet);
		jdbc.update("insert into buddyup.catalog_mode_party_sizes (source_catalog, mode_id, party_size) values (?, ?, 5)",
				source, casual);
		support = role("support", 2);
		damage = role("damage", 3);
		pc = platform("PC", true);
		console = platform("Console", true);
		gold = rank(rankSet, "gold");
		silver = rank(rankSet, "silver");
	}

	@Test
	@DisplayName("[createPublication] Should Create Positions By Quantity And By Role - When The Mode Allows Them")
	void shouldCreatePositionsByQuantityAndByRoleWhenModeAllowsThem() throws Exception {
		var response = send("POST", PUBLICATIONS, publication(casual, position(null, 2, Map.of())), ownerToken);
		var quantity = read(response, 201);
		assertThat(response.headers().firstValue("Location")).contains(PUBLICATIONS + "/" + quantity.path("id").asText());
		assertThat(quantity.path("positions").get(0).path("roleId").isNull()).isTrue();
		assertThat(quantity.path("positions").get(0).path("open").asInt()).isEqualTo(2);
		assertThat(quantity.path("positions").get(0).path("requirements").size()).isZero();
		assertThat(quantity.path("ownerId").asText()).isEqualTo(owner.toString());
		var rankedPublication = read(send("POST", PUBLICATIONS, publication(ranked,
				position(support, 2, Map.of("rankIds", List.of(publicId("ranks", gold))))), token(account())), 201);
		assertThat(rankedPublication.path("positions").get(0).path("roleId").asText())
				.isEqualTo(publicId("game_roles", support).toString());
		assertThat(read(send("GET", path(quantity), null, ownerToken), 200)).isEqualTo(quantity);
		assertThat(read(send("GET", path(quantity), null, token(account())), 200)).isEqualTo(quantity);
	}

	@Test
	@DisplayName("[createPublication] Should Reject Invalid Positions - When They Exceed Capacity Or Conflict With The Catalog")
	void shouldRejectInvalidPositionsWhenTheyExceedCapacityOrConflictWithTheCatalog() throws Exception {
		assertProblem(send("POST", PUBLICATIONS, Map.of("kind", "UNKNOWN"), ownerToken), 400, "VALIDATION_FAILED");
		assertProblem(create(casual, position(null, 0, Map.of())), 400, "VALIDATION_FAILED");
		assertProblem(create(casual, position(null, 5, Map.of())), 422, "INCOMPATIBLE_REQUIREMENTS");
		assertProblem(create(ranked, position(support, 1, Map.of()), position(support, 2, Map.of())),
				422, "INCOMPATIBLE_REQUIREMENTS");
		assertProblem(create(ranked, position(null, 1, Map.of())), 400, "VALIDATION_FAILED");
		assertProblem(create(casual, position(support, 1, Map.of())), 400, "VALIDATION_FAILED");
		assertProblem(create(ranked, position(support, 1, Map.of("rankIds", List.of(UUID.randomUUID())))),
				422, "INCOMPATIBLE_REQUIREMENTS");
		var unavailable = platform("Unavailable", false);
		assertProblem(create(ranked, position(support, 1, Map.of("platformIds", List.of(publicId("platforms", unavailable))))),
				422, "INCOMPATIBLE_REQUIREMENTS");
		jdbc.update("update buddyup.catalog_game_modes set is_active = false where source_catalog = ? and id = ?", source, ranked);
		assertProblem(create(ranked, position(support, 1, Map.of())), 422, "INCOMPATIBLE_REQUIREMENTS");
		assertThat(publicationCount()).isZero();
	}

	@Test
	@DisplayName("[getPublication] Should Expire At Exactly Twenty Minutes - When The Deadline Is Reached")
	void shouldExpireAtExactlyTwentyMinutesWhenDeadlineIsReached() throws Exception {
		var slot = position(null, 1, Map.of());
		var created = read(create(casual, slot), 201);
		String path = path(created);
		assertThat(Instant.parse(created.path("expiresAt").asText())).isEqualTo(START.plusSeconds(1_200));
		clock.instant = START.plusSeconds(1_199);
		assertThat(read(send("GET", path, null, ownerToken), 200).path("status").asText()).isEqualTo("OPEN");
		assertProblem(create(casual, slot), 409, "PUBLICATION_LIMIT_REACHED");
		clock.instant = START.plusSeconds(1_200);
		var expired = read(send("GET", path, null, ownerToken), 200);
		assertThat(expired.path("status").asText()).isEqualTo("EXPIRED");
		assertThat(expired.path("revision").asInt()).isEqualTo(2);
		assertThat(expired.path("positions").get(0).path("open").asInt()).isZero();
		assertProblem(send("PATCH", path, Map.of("revision", 1, "positions", List.of(slot)), ownerToken),
				409, "STATE_CONFLICT");
		assertProblem(send("POST", path + "/close", null, ownerToken), 409, "STATE_CONFLICT");
		read(create(casual, slot), 201);
		assertThat(read(send("GET", path, null, ownerToken), 200)).isEqualTo(expired);
		assertThat(jdbc.queryForObject("select status from buddyup.spot_publication where id = ?", String.class, id(created)))
				.isEqualTo("EXPIRED");
	}

	@Test
	@DisplayName("[createPublication] Should Persist Exactly One Publication - When The Same Owner Publishes Concurrently")
	void shouldPersistExactlyOnePublicationWhenSameOwnerPublishesConcurrently() throws Exception {
		var request = publication(casual, position(null, 1, Map.of()));
		var first = http.sendAsync(request("POST", PUBLICATIONS, request, bearer(ownerToken)), HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(request("POST", PUBLICATIONS, request, bearer(ownerToken)), HttpResponse.BodyHandlers.ofString());
		CompletableFuture.allOf(first, second).join();
		assertThat(List.of(first.join().statusCode(), second.join().statusCode())).containsExactlyInAnyOrder(201, 409);
		assertProblem(first.join().statusCode() == 409 ? first.join() : second.join(), 409, "PUBLICATION_LIMIT_REACHED");
		assertThat(publicationCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("[updatePublication] Should Close Only Incompatible Applications - When The Selected Positions Change")
	void shouldCloseOnlyIncompatibleApplicationsWhenSelectedPositionsChange() throws Exception {
		var created = read(create(ranked, position(support, 1, Map.of()), position(damage, 1, Map.of())), 201);
		var positions = created.path("positions");
		UUID supportId = id(positions.get(0));
		UUID damageId = id(positions.get(1));
		UUID losesRank = apply(id(created), candidate(pc, silver), supportId);
		UUID keepsAnotherOption = apply(id(created), candidate(pc, silver), supportId, damageId);
		UUID keepsUnverifiedRank = apply(id(created), candidate(pc, null), supportId);
		UUID losesPlatform = apply(id(created), candidate(console, gold), supportId);
		UUID keepsCompatibleRank = apply(id(created), candidate(pc, gold), supportId);
		var newSupport = position(support, 2, Map.of("platformIds", List.of(publicId("platforms", pc)),
				"rankIds", List.of(publicId("ranks", gold))));
		var updatedBody = Map.of("revision", 1, "positions", List.of(position(damage, 1, Map.of()), newSupport));
		assertProblem(send("PATCH", path(created), updatedBody, token(account())), 403, "ACTION_FORBIDDEN");
		assertThat(application(losesRank)).containsEntry("status", "PENDING");
		var updated = read(send("PATCH", path(created), updatedBody, ownerToken), 200);
		assertThat(updated.path("revision").asInt()).isEqualTo(2);
		assertThat(updated.path("expiresAt")).isEqualTo(created.path("expiresAt"));
		assertThat(id(updated.path("positions").get(0))).isEqualTo(damageId);
		assertThat(id(updated.path("positions").get(1))).isEqualTo(supportId);
		assertThat(updated.path("positions").get(1).path("quantity").asInt()).isEqualTo(2);
		for (UUID closed : List.of(losesRank, losesPlatform)) {
			assertThat(application(closed)).containsEntry("status", "CLOSED")
					.containsEntry("close_reason", "REQUIREMENTS_CHANGED");
			assertThat(application(closed).get("closed_at")).isNotNull();
		}
		for (UUID retained : List.of(keepsAnotherOption, keepsUnverifiedRank, keepsCompatibleRank)) {
			assertThat(application(retained)).containsEntry("status", "PENDING").containsEntry("close_reason", null);
		}
		var stale = assertProblem(send("PATCH", path(created), updatedBody, ownerToken), 409, "STATE_CONFLICT");
		assertThat(stale.path("current").path("revision").asInt()).isEqualTo(2);
		assertThat(read(send("GET", path(created), null, ownerToken), 200)).isEqualTo(updated);
	}

	@Test
	@DisplayName("[updatePublication] Should Preserve Existing Occupancy - When A Replacement Would Remove An Occupied Position")
	void shouldPreserveExistingOccupancyWhenReplacementWouldRemoveOccupiedPosition() throws Exception {
		var created = read(create(ranked, position(support, 1, Map.of()), position(damage, 1, Map.of())), 201);
		var occupied = id(created.path("positions").get(0));
		jdbc.update("update buddyup.spot_publication_position set occupied = 1 where id = ?", occupied);
		assertProblem(send("PATCH", path(created), Map.of("revision", 1, "positions", List.of(position(damage, 1, Map.of()))),
				ownerToken), 409, "STATE_CONFLICT");
		var current = read(send("GET", path(created), null, ownerToken), 200);
		assertThat(current.path("revision").asLong()).isEqualTo(1);
		assertThat(id(current.path("positions").get(0))).isEqualTo(occupied);
		assertThat(current.path("positions").get(0).path("open").asInt()).isZero();
	}

	@Test
	@DisplayName("[closePublication] Should Require An Authorized Owner - When Closing A Publication")
	void shouldRequireAnAuthorizedOwnerWhenClosingPublication() throws Exception {
		var created = read(create(casual, position(null, 1, Map.of())), 201);
		var application = apply(id(created), account(), id(created.path("positions").get(0)));
		var closePath = path(created) + "/close";
		assertProblem(send("GET", path(created), null, null), 401, "SESSION_REQUIRED");
		assertProblem(send("GET", PUBLICATIONS + "/" + UUID.randomUUID(), null, ownerToken), 404, "PUBLICATION_NOT_FOUND");
		assertProblem(send("GET", PUBLICATIONS + "/invalid", null, ownerToken), 400, "VALIDATION_FAILED");
		assertProblem(send("POST", closePath, null, token(account())), 403, "ACTION_FORBIDDEN");
		assertThat(application(application)).containsEntry("status", "PENDING");
		var login = http.send(request("POST", "/v1/auth/login", login(owner, "WEB"), Map.of("Origin", ORIGIN)),
				HttpResponse.BodyHandlers.ofString());
		var webSession = read(login, 200).path("session");
		String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
		var withoutCsrf = http.send(request("POST", closePath, null, Map.of("Origin", ORIGIN, "Cookie", cookie)),
				HttpResponse.BodyHandlers.ofString());
		assertProblem(withoutCsrf, 403, "CSRF_INVALID");
		var withCsrf = http.send(request("POST", closePath, null, Map.of("Origin", ORIGIN, "Cookie", cookie,
				"X-CSRF-Token", webSession.path("csrfToken").asText())), HttpResponse.BodyHandlers.ofString());
		var closed = read(withCsrf, 200);
		assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(closed.path("closeReason").asText()).isEqualTo("AUTHOR_CLOSED");
		assertThat(application(application)).containsEntry("status", "CLOSED").containsEntry("close_reason", "PUBLICATION_CLOSED");
		assertThat(read(send("POST", closePath, null, ownerToken), 200)).isEqualTo(closed);
		read(create(casual, position(null, 1, Map.of())), 201);
	}

	private UUID account() {
		var id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, now(), ?, 'ACTIVE', now())
				""", id, id + "@example.test", passwords.encode(PASSWORD));
		jdbc.update("""
				insert into buddyup.player_profile (account_id, display_name, nickname, nickname_key, country_or_region_code)
				values (?, 'Test player', ?, ?, 'BR')
				""", id, id.toString(), id.toString());
		return id;
	}

	private UUID candidate(UUID platform, UUID rank) {
		UUID player = account();
		UUID profile = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.player_game_profile (id, account_id, source_catalog, game_id, created_at, updated_at)
				values (?, ?, ?, ?, now(), now())
				""", profile, player, source, game);
		jdbc.update("""
				insert into buddyup.player_game_platform (profile_id, source_catalog, game_id, platform_id, game_identifier, is_primary)
				values (?, ?, ?, ?, 'player', true)
				""", profile, source, game, platform);
		if (rank != null) jdbc.update("""
				insert into buddyup.player_mode_metric
				    (id, profile_id, source_catalog, game_id, mode_id, platform_id, context_code, metric_type, rank_id, updated_at)
				values (?, ?, ?, ?, ?, ?, 'current', 'rank', ?, now())
				""", UUID.randomUUID(), profile, source, game, ranked, platform, rank);
		return player;
	}

	private UUID role(String code, int max) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_game_roles (source_catalog, id, game_id, code, name, is_active)
				values (?, ?, ?, ?, ?, true)
				""", source, id, game, code, code);
		jdbc.update("""
				insert into buddyup.catalog_mode_roles (source_catalog, mode_id, role_id, game_id, max_slots_per_team)
				values (?, ?, ?, ?, ?)
				""", source, ranked, id, game, max);
		return id;
	}

	private UUID platform(String name, boolean available) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_platforms (source_catalog, id, name, slug, abbreviation) values (?, ?, ?, ?, ?)
				""", source, id, name, name.toLowerCase(java.util.Locale.ROOT), name);
		jdbc.update("""
				insert into buddyup.catalog_game_platforms (source_catalog, game_id, platform_id, is_enabled) values (?, ?, ?, ?)
				""", source, game, id, available);
		return id;
	}

	private UUID rank(UUID rankSet, String code) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_ranks (source_catalog, id, rank_set_id, code, name, sort_order, is_active)
				values (?, ?, ?, ?, ?, 1, true)
				""", source, id, rankSet, code, code);
		return id;
	}

	private UUID apply(UUID publicationId, UUID applicant, UUID... positions) {
		UUID application = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.spot_application (id, publication_id, applicant_id, status, created_at)
				values (?, ?, ?, 'PENDING', now())
				""", application, publicationId, applicant);
		for (UUID position : positions) jdbc.update("""
				insert into buddyup.spot_application_position (publication_id, application_id, position_id) values (?, ?, ?)
				""", publicationId, application, position);
		return application;
	}

	private Map<String, Object> application(UUID id) {
		return jdbc.queryForMap("select status, close_reason, closed_at from buddyup.spot_application where id = ?", id);
	}

	private long publicationCount() {
		return jdbc.queryForObject("select count(*) from buddyup.spot_publication where owner_id = ?", Long.class, owner);
	}

	private UUID publicId(String table, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?, ?, ?)::text)::uuid", UUID.class, table, source, rawId);
	}

	private Map<String, Object> login(UUID player, String client) {
		return Map.of("email", player + "@example.test", "password", PASSWORD, "client", client);
	}

	private String token(UUID player) throws Exception {
		return read(send("POST", "/v1/auth/login", login(player, "MOBILE"), null), 200).path("sessionToken").asText();
	}

	private HttpResponse<String> create(UUID mode, PositionInput... positions) throws Exception {
		return send("POST", PUBLICATIONS, publication(mode, positions), ownerToken);
	}

	private Map<String, Object> publication(UUID mode, PositionInput... positions) {
		return Map.of("kind", "SPOT_GROUP", "gameId", publicId("games", game), "modeId", publicId("game_modes", mode),
				"positions", List.of(positions));
	}

	private PositionInput position(UUID role, int quantity, Map<String, List<UUID>> requirements) {
		return new PositionInput(role == null ? null : publicId("game_roles", role), quantity,
				new PositionRequirements(requirements.get("platformIds"), requirements.get("rankIds"), null, null));
	}

	private String path(JsonNode publication) {
		return PUBLICATIONS + "/" + id(publication);
	}

	private UUID id(JsonNode node) {
		return UUID.fromString(node.path("id").asText());
	}

	private JsonNode assertProblem(HttpResponse<String> response, int status, String code) {
		var problem = read(response, status);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(type ->
				assertThat(type).startsWith("application/problem+json"));
		assertThat(problem.path("code").asText()).isEqualTo(code);
		return problem;
	}

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private HttpResponse<String> send(String method, String path, Object body, String token) throws Exception {
		return http.send(request(method, path, body, bearer(token)), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest request(String method, String path, Object body, Map<String, String> headers) {
		var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
		headers.forEach(builder::header);
		if (body == null) return builder.method(method, HttpRequest.BodyPublishers.noBody()).build();
		return builder.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
	}

	private Map<String, String> bearer(String token) {
		return token == null ? Map.of() : Map.of("Authorization", "Bearer " + token);
	}

	@TestConfiguration
	static class ClockConfiguration {
		@Bean
		@Primary
		PublicationClock publicationClock() {
			return new PublicationClock();
		}
	}

	static class PublicationClock extends Clock {
		private volatile Instant instant = START;

		@Override
		public Instant instant() { return instant; }

		@Override
		public ZoneId getZone() { return ZoneOffset.UTC; }

		@Override
		public Clock withZone(ZoneId zone) { return Clock.fixed(instant, zone); }
	}
}
