package com.buddyup.api.matchmaking.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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

import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-registration-key-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test"})
class RecruitmentHttpTest {
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String INTERACTIONS = "/v1/interactions/";
	private static final String PASSWORD = "recruitment-test-password";
	private static final Instant START = Instant.parse("2026-11-30T15:00:00Z");
	private static final Duration WEEK = Duration.ofDays(7);

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired TestClock clock;

	private final HttpClient http = HttpClient.newHttpClient();
	private String source;
	private UUID game;
	private UUID mode;
	private UUID platform;
	private UUID support;
	private UUID damage;
	private UUID publicGame;
	private UUID publicMode;
	private Player owner;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		owner = player();
		source = "recruitment-test-" + UUID.randomUUID();
		game = UUID.randomUUID();
		mode = UUID.randomUUID();
		platform = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Recruitment', 'recruitment', true)
				""", source, game);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, true, false, true)
				""", source, mode, game);
		jdbc.update("""
				insert into buddyup.catalog_platforms (source_catalog,id,name,slug,abbreviation) values (?,?,'PC','pc','PC')
				""", source, platform);
		jdbc.update("""
				insert into buddyup.catalog_game_platforms (source_catalog,game_id,platform_id,is_enabled) values (?,?,?,true)
				""", source, game, platform);
		support = role("support", 2);
		damage = role("damage", 3);
		publicGame = publicId("games", game);
		publicMode = publicId("game_modes", mode);
	}

	@Test
	@DisplayName("[createPublication] Should Keep Each Flow And Deadline Independent - When An Owner Publishes For The Same Game")
	void shouldKeepEachFlowAndDeadlineIndependentWhenOwnerPublishesForSameGame() throws Exception {
		var spot = create("SPOT_GROUP", position(support, 1));
		var recurring = create("RECURRING_RECRUITMENT", position(support, 2), position(damage, 3));
		assertThat(recurring.path("kind").asText()).isEqualTo("RECURRING_RECRUITMENT");
		assertThat(expiresAt(spot)).isEqualTo(START.plusSeconds(1200));
		assertThat(expiresAt(recurring)).isEqualTo(START.plus(WEEK));
		assertThat(read(send("GET", publicationPath(spot), null, owner), 200)).isEqualTo(spot);
		assertThat(read(send("GET", publicationPath(recurring), null, owner), 200)).isEqualTo(recurring);
		assertProblem(send("POST", PUBLICATIONS, publication("RECURRING_RECRUITMENT", position(support, 1)), owner),
				409, "PUBLICATION_LIMIT_REACHED");
		assertProblem(send("POST", publicationPath(spot) + "/reopen", null, owner), 409, "STATE_CONFLICT");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Close Only Candidates Without An Eligible Alternative - When One Position Is Filled")
	void shouldCloseOnlyCandidatesWithoutEligibleAlternativeWhenOnePositionIsFilled() throws Exception {
		var publication = create("RECURRING_RECRUITMENT", position(support, 1), position(damage, 1));
		var supportPosition = positionId(publication, 0);
		var damagePosition = positionId(publication, 1);
		var accepted = apply(publication, player(), supportPosition);
		var onlySupport = apply(publication, player(), supportPosition);
		var supportPlayer = player();
		preferences(supportPlayer, support);
		var incompatibleAlternative = apply(publication, supportPlayer, supportPosition, damagePosition);
		var either = apply(publication, player(), supportPosition, damagePosition);
		assertThat(expiresAt(either)).isEqualTo(expiresAt(publication));
		var result = read(send("POST", interactionPath(accepted) + "/accept", null, owner), 200);
		assertThat(result.path("status").asText()).isEqualTo("ACCEPTED");
		assertThat(result.path("warnings").values().stream().map(JsonNode::asText).toList())
				.contains("PLATFORM_NOT_PROVIDED", "ROLE_NOT_PROVIDED");
		assertThat(getInteraction(onlySupport, owner).path("closeReason").asText()).isEqualTo("SLOT_FILLED");
		assertThat(getInteraction(incompatibleAlternative, owner).path("closeReason").asText()).isEqualTo("SLOT_FILLED");
		assertThat(getInteraction(either, owner).path("status").asText()).isEqualTo("PENDING");
		assertThat(read(send("GET", publicationPath(publication), null, owner), 200).path("positions").get(1).path("open").asInt())
				.isEqualTo(1);
		read(send("POST", interactionPath(either) + "/accept", null, owner), 200);
		assertThat(jdbc.queryForObject("select accepted_position_id from buddyup.recruitment_application where id = ?",
				UUID.class, id(either))).isEqualTo(damagePosition);
		assertThat(read(send("GET", publicationPath(publication), null, owner), 200).path("status").asText()).isEqualTo("FULL");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Occupy Exactly One Position - When Two Acceptances Compete For The Last Slot")
	void shouldOccupyExactlyOnePositionWhenTwoAcceptancesCompeteForLastSlot() throws Exception {
		var publication = create("RECURRING_RECRUITMENT", position(support, 1));
		var position = positionId(publication, 0);
		var first = apply(publication, player(), position);
		var second = apply(publication, player(), position);
		var firstResponse = http.sendAsync(request("POST", interactionPath(first) + "/accept", null, owner),
				HttpResponse.BodyHandlers.ofString());
		var secondResponse = http.sendAsync(request("POST", interactionPath(second) + "/accept", null, owner),
				HttpResponse.BodyHandlers.ofString());
		var outcomes = List.of(firstResponse.get(20, TimeUnit.SECONDS), secondResponse.get(20, TimeUnit.SECONDS));
		assertThat(outcomes).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
		var conflict = read(outcomes.stream().filter(result -> result.statusCode() == 409).findFirst().orElseThrow(), 409);
		assertThat(conflict.path("code").asText()).isEqualTo("SLOT_UNAVAILABLE");
		assertThat(conflict.path("current").path("openSlots").asInt()).isZero();
		assertThat(jdbc.queryForObject("select occupied from buddyup.recruitment_publication_position where id = ?",
				Integer.class, position)).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.recruitment_application where accepted_position_id = ?",
				Long.class, position)).isEqualTo(1L);
	}

	@Test
	@DisplayName("[acceptInteraction] Should Persist Requirement Closure Without Occupying - When The Applicant Changes Roles")
	void shouldPersistRequirementClosureWithoutOccupyingWhenApplicantChangesRoles() throws Exception {
		var publication = create("RECURRING_RECRUITMENT", position(support, 1));
		var applicant = player();
		var profile = preferences(applicant, support);
		var application = apply(publication, applicant, positionId(publication, 0));
		jdbc.update("update buddyup.player_game_role set role_id = ? where profile_id = ?", damage, profile);
		assertProblem(send("POST", interactionPath(application) + "/accept", null, owner), 422, "INCOMPATIBLE_REQUIREMENTS");
		var closed = getInteraction(application, applicant);
		assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(closed.path("closeReason").asText()).isEqualTo("REQUIREMENTS_CHANGED");
		assertThat(read(send("GET", publicationPath(publication), null, owner), 200)).isEqualTo(publication);
	}

	@Test
	@DisplayName("[updatePublication] Should Close Only Affected Applications - When An Owner Removes One Position")
	void shouldCloseOnlyAffectedApplicationsWhenOwnerRemovesOnePosition() throws Exception {
		var publication = create("RECURRING_RECRUITMENT", position(support, 1), position(damage, 1));
		var first = apply(publication, player(), positionId(publication, 0));
		var second = apply(publication, player(), positionId(publication, 1));
		var patch = Map.of("revision", 1, "positions", List.of(position(damage, 1)));
		assertProblem(send("PATCH", publicationPath(publication), patch, player()), 403, "ACTION_FORBIDDEN");
		var updated = read(send("PATCH", publicationPath(publication), patch, owner), 200);
		assertThat(positionId(updated, 0)).isEqualTo(positionId(publication, 1));
		assertThat(expiresAt(updated)).isEqualTo(expiresAt(publication));
		assertThat(getInteraction(first, owner).path("closeReason").asText()).isEqualTo("REQUIREMENTS_CHANGED");
		assertThat(getInteraction(second, owner).path("status").asText()).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("[reopenRecruitmentPublication] Should Start A New Week And Keep Old Applications Expired - When The Owner Reopens")
	void shouldStartNewWeekAndKeepOldApplicationsExpiredWhenOwnerReopens() throws Exception {
		var publication = create("RECURRING_RECRUITMENT", position(support, 1));
		var applicant = player();
		var application = apply(publication, applicant, positionId(publication, 0));
		clock.setInstant(START.plus(WEEK));
		var expired = read(send("GET", publicationPath(publication), null, owner), 200);
		assertThat(expired.path("status").asText()).isEqualTo("EXPIRED");
		assertProblem(send("POST", interactionPath(application) + "/accept", null, owner), 409, "INTERACTION_EXPIRED");
		var reopened = read(send("POST", publicationPath(publication) + "/reopen", null, owner), 200);
		assertThat(id(reopened)).isEqualTo(id(publication));
		assertThat(expiresAt(reopened)).isEqualTo(clock.instant().plus(WEEK));
		assertThat(reopened.path("revision").asLong()).isGreaterThan(expired.path("revision").asLong());
		assertThat(getInteraction(application, applicant).path("status").asText()).isEqualTo("EXPIRED");
		assertThat(id(apply(reopened, applicant, positionId(reopened, 0)))).isNotEqualTo(id(application));
	}

	@Test
	@DisplayName("[reopenRecruitmentPublication] Should Preserve Capacity And Enforce The Active Limit - When Reopening A Closed Listing")
	void shouldPreserveCapacityAndEnforceActiveLimitWhenReopeningClosedListing() throws Exception {
		var publication = create("RECURRING_RECRUITMENT", position(support, 2));
		var accepted = apply(publication, player(), positionId(publication, 0));
		var pending = apply(publication, player(), positionId(publication, 0));
		read(send("POST", interactionPath(accepted) + "/accept", null, owner), 200);
		read(send("POST", publicationPath(publication) + "/close", null, owner), 200);
		assertThat(getInteraction(pending, owner).path("closeReason").asText()).isEqualTo("PUBLICATION_CLOSED");
		var another = create("RECURRING_RECRUITMENT", position(support, 1));
		assertProblem(send("POST", publicationPath(publication) + "/reopen", null, owner), 409, "PUBLICATION_LIMIT_REACHED");
		read(send("POST", publicationPath(another) + "/close", null, owner), 200);
		clock.setInstant(START.plusSeconds(600));
		var reopened = read(send("POST", publicationPath(publication) + "/reopen", null, owner), 200);
		assertThat(expiresAt(reopened)).isEqualTo(clock.instant().plus(WEEK));
		assertThat(reopened.path("positions").get(0).path("open").asInt()).isEqualTo(1);
		assertThat(getInteraction(accepted, owner).path("status").asText()).isEqualTo("ACCEPTED");
	}

	@Test
	@DisplayName("[applyToPublication] Should Enforce Visibility And Participation - When Accounts Read And Change Applications")
	void shouldEnforceVisibilityAndParticipationWhenAccountsReadAndChangeApplications() throws Exception {
		var publication = create("RECURRING_RECRUITMENT", position(support, 1));
		var route = publicationPath(publication) + "/applications";
		var position = positionId(publication, 0);
		var candidate = player();
		assertProblem(send("POST", route, Map.of("positionIds", List.of(position)), null), 401, "SESSION_REQUIRED");
		assertProblem(send("POST", route, Map.of("positionIds", List.of(position)), owner), 403, "ACTION_FORBIDDEN");
		assertProblem(send("POST", route, Map.of("positionIds", List.of(position, position)), candidate), 400, "VALIDATION_FAILED");
		var application = apply(publication, candidate, position);
		assertThat(application.path("kind").asText()).isEqualTo("RECURRING_APPLICATION");
		assertThat(application.path("availabilityId").isNull()).isTrue();
		assertProblem(send("GET", interactionPath(application), null, player()), 404, "INTERACTION_NOT_FOUND");
		assertProblem(send("POST", route, Map.of("positionIds", List.of(position)), candidate), 409, "STATE_CONFLICT");
		assertProblem(send("POST", interactionPath(application) + "/accept", null, candidate), 403, "ACTION_FORBIDDEN");
		assertThat(read(send("POST", interactionPath(application) + "/cancel", null, candidate), 200).path("status").asText())
				.isEqualTo("CANCELLED");
		var second = apply(publication, candidate, position);
		assertThat(read(send("POST", interactionPath(second) + "/decline", null, owner), 200).path("status").asText())
				.isEqualTo("DECLINED");
	}

	private UUID role(String code, int capacity) {
		var id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_game_roles (source_catalog,id,game_id,code,name,is_active) values (?,?,?,?,?,true)
				""", source, id, game, code, code);
		jdbc.update("""
				insert into buddyup.catalog_mode_roles (source_catalog,mode_id,role_id,game_id,max_slots_per_team)
				values (?,?,?,?,?)
				""", source, mode, id, game, capacity);
		return id;
	}

	private Player player() throws Exception {
		var id = UUID.randomUUID();
		var email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id,email_normalized,email_verified_at,password_hash,state,created_at)
				values (?,?,?,?,'ACTIVE',?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		var login = Map.of("client", "MOBILE", "email", email, "password", PASSWORD, "rememberMe", true);
		return new Player(id, read(send("POST", "/v1/auth/login", login, null), 200).path("sessionToken").asText());
	}

	private UUID preferences(Player player, UUID role) {
		var id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.player_profile (account_id,display_name,nickname,nickname_key,country_or_region_code)
				values (?,'Recruitment tester',?,?,'BR')
				""", player.id(), player.id().toString(), player.id().toString());
		jdbc.update("""
				insert into buddyup.player_game_profile (id,account_id,source_catalog,game_id,created_at,updated_at)
				values (?,?,?,?,now(),now())
				""", id, player.id(), source, game);
		jdbc.update("""
				insert into buddyup.player_game_platform (profile_id,source_catalog,game_id,platform_id,game_identifier,is_primary)
				values (?,?,?,?,'test',true)
				""", id, source, game, platform);
		jdbc.update("insert into buddyup.player_game_role (profile_id,source_catalog,game_id,role_id) values (?,?,?,?)",
				id, source, game, role);
		return id;
	}

	private UUID publicId(String type, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid", UUID.class,
				type, source, rawId);
	}

	private Map<String, Object> position(UUID role, int quantity) {
		return Map.of("roleId", publicId("game_roles", role), "quantity", quantity);
	}

	private Map<String, Object> publication(String kind, Object... positions) {
		return Map.of("kind", kind, "gameId", publicGame, "modeId", publicMode, "positions", List.of(positions));
	}

	private JsonNode create(String kind, Object... positions) throws Exception {
		return read(send("POST", PUBLICATIONS, publication(kind, positions), owner), 201);
	}

	private JsonNode apply(JsonNode publication, Player applicant, UUID... positions) throws Exception {
		var response = send("POST", publicationPath(publication) + "/applications", Map.of("positionIds", List.of(positions)), applicant);
		var application = read(response, 201);
		assertThat(response.headers().firstValue("Location")).contains(interactionPath(application));
		return application;
	}

	private JsonNode getInteraction(JsonNode application, Player actor) throws Exception {
		return read(send("GET", interactionPath(application), null, actor), 200);
	}

	private UUID id(JsonNode resource) {
		return UUID.fromString(resource.path("id").asText());
	}

	private UUID positionId(JsonNode publication, int index) {
		return id(publication.path("positions").get(index));
	}

	private String publicationPath(JsonNode publication) {
		return PUBLICATIONS + "/" + id(publication);
	}

	private String interactionPath(JsonNode interaction) {
		return INTERACTIONS + id(interaction);
	}

	private Instant expiresAt(JsonNode resource) {
		return Instant.parse(resource.path("expiresAt").asText());
	}

	private void assertProblem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(value ->
				assertThat(value).startsWith("application/problem+json"));
	}

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private HttpResponse<String> send(String method, String path, Object body, Player actor) throws Exception {
		return http.send(request(method, path, body, actor), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest request(String method, String path, Object body, Player actor) {
		var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		if (actor != null) builder.header("Authorization", "Bearer " + actor.token());
		if (body == null) return builder.method(method, HttpRequest.BodyPublishers.noBody()).build();
		return builder.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
	}

	private record Player(UUID id, String token) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock recruitmentClock() {
			return new TestClock(START);
		}
	}
}
