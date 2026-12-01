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
class SpotApplicationHttpTest {
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String PASSWORD = "spot-application-test-password";
	private static final Instant START = Instant.parse("2026-11-30T16:00:00Z");

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired TestClock clock;

	private final HttpClient http = HttpClient.newHttpClient();
	private UUID game;
	private UUID mode;
	private Player owner;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		owner = player();
		var source = "spot-application-" + UUID.randomUUID();
		var rawGame = UUID.randomUUID();
		var rawMode = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Spot Test', 'spot-test', true)
				""", source, rawGame);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, false, false, true)
				""", source, rawMode, rawGame);
		game = publicId("games", source, rawGame);
		mode = publicId("game_modes", source, rawMode);
	}

	@Test
	@DisplayName("[applyToPublication] Should Enforce Access And Unique Active Applications - When Submitting Several Options")
	void shouldEnforceAccessAndUniqueActiveApplicationsWhenSubmittingSeveralOptions() throws Exception {
		var publication = create(1, 1);
		var route = publicationPath(publication) + "/applications";
		var first = position(publication, 0);
		var second = position(publication, 1);
		var candidate = player();
		var choices = Map.of("positionIds", List.of(first, second));
		problem(send("POST", route, choices, null), 401, "SESSION_REQUIRED");
		problem(send("POST", route, choices, owner), 403, "ACTION_FORBIDDEN");
		problem(send("POST", route, Map.of("positionIds", List.of(first, first)), candidate), 400, "VALIDATION_FAILED");
		var application = apply(publication, candidate, first, second);
		assertThat(application.path("kind").asText()).isEqualTo("SPOT_APPLICATION");
		assertThat(application.path("status").asText()).isEqualTo("PENDING");
		assertThat(application.path("positionIds").values().stream().map(JsonNode::asText))
				.containsExactlyInAnyOrder(first.toString(), second.toString());
		assertThat(expiresAt(application)).isEqualTo(expiresAt(publication));
		problem(send("GET", interactionPath(application), null, player()), 404, "INTERACTION_NOT_FOUND");
		problem(send("POST", route, choices, candidate), 409, "STATE_CONFLICT");
		problem(action(application, "accept", candidate), 403, "ACTION_FORBIDDEN");
		assertThat(read(action(application, "decline", owner), 200).path("status").asText()).isEqualTo("DECLINED");
		var replacement = apply(publication, candidate, second);
		assertThat(read(action(replacement, "cancel", candidate), 200).path("status").asText()).isEqualTo("CANCELLED");
		assertThat(occupied(first)).isZero();
		assertThat(occupied(second)).isZero();
	}

	@Test
	@DisplayName("[acceptInteraction] Should Occupy Exactly One Position - When Two Acceptances Compete For The Last Spot")
	void shouldOccupyExactlyOnePositionWhenTwoAcceptancesCompeteForTheLastSpot() throws Exception {
		var publication = create(1);
		var position = position(publication, 0);
		var first = apply(publication, player(), position);
		var second = apply(publication, player(), position);
		var firstResult = http.sendAsync(request("POST", interactionPath(first) + "/accept", null, owner),
				HttpResponse.BodyHandlers.ofString());
		var secondResult = http.sendAsync(request("POST", interactionPath(second) + "/accept", null, owner),
				HttpResponse.BodyHandlers.ofString());
		var responses = List.of(firstResult.get(20, TimeUnit.SECONDS), secondResult.get(20, TimeUnit.SECONDS));
		assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
		var rejected = responses.stream().filter(response -> response.statusCode() == 409).findFirst().orElseThrow();
		var state = problem(rejected, 409, "SLOT_UNAVAILABLE").path("current");
		assertThat(state.path("status").asText()).isEqualTo("FULL");
		assertThat(state.path("publicationId").asText()).isEqualTo(id(publication).toString());
		assertThat(state.path("revision").asInt()).isEqualTo(2);
		assertThat(state.path("openSlots").asInt()).isZero();
		assertThat(occupied(position)).isEqualTo(1);
		assertThat(jdbc.queryForList("""
				select status from buddyup.spot_application where publication_id = ?
				""", String.class, id(publication))).containsExactlyInAnyOrder("ACCEPTED", "CLOSED");
		assertThat(jdbc.queryForObject("""
				select accepted_position_id from buddyup.spot_application where publication_id = ? and status = 'ACCEPTED'
				""", UUID.class, id(publication))).isEqualTo(position);
	}

	@Test
	@DisplayName("[leaveAcceptedInteraction] Should Free A Spot Once And Preserve The Deadline - When The Publication Is Open")
	void shouldFreeASpotOnceAndPreserveTheDeadlineWhenThePublicationIsOpen() throws Exception {
		var publication = create(2);
		var position = position(publication, 0);
		var participant = player();
		var application = apply(publication, participant, position);
		read(action(application, "accept", owner), 200);
		clock.setInstant(START.plus(Duration.ofMinutes(5)));
		problem(action(application, "leave", owner), 403, "ACTION_FORBIDDEN");
		problem(action(application, "remove", player()), 404, "INTERACTION_NOT_FOUND");
		var outcome = read(action(application, "leave", participant), 200);
		var closed = outcome.path("interaction");
		assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(closed.path("closeReason").asText()).isEqualTo("PARTICIPANT_LEFT");
		assertThat(Instant.parse(closed.path("acceptedAt").asText())).isEqualTo(START);
		assertThat(Instant.parse(closed.path("closedAt").asText())).isEqualTo(clock.instant());
		var updated = outcome.path("publication");
		assertThat(updated.path("status").asText()).isEqualTo("OPEN");
		assertThat(updated.path("revision").asInt()).isEqualTo(3);
		assertThat(expiresAt(updated)).isEqualTo(expiresAt(publication));
		assertThat(updated.path("positions").get(0).path("open").asInt()).isEqualTo(2);
		problem(action(application, "leave", participant), 409, "STATE_CONFLICT");
		assertThat(occupied(position)).isZero();
	}

	@Test
	@DisplayName("[removeAcceptedParticipant] Should Reopen And Require Eligible Candidates To Reconfirm - When Removed At Thirty Minutes")
	void shouldReopenAndRequireEligibleCandidatesToReconfirmWhenRemovedAtThirtyMinutes() throws Exception {
		var publication = create(1, 1);
		var first = position(publication, 0);
		var second = position(publication, 1);
		var removed = player();
		var eligible = player();
		var ineligible = player();
		var accepted = apply(publication, removed, first);
		var other = apply(publication, player(), second);
		var waiting = apply(publication, eligible, first);
		var blocked = apply(publication, ineligible, second);
		read(action(accepted, "accept", owner), 200);
		read(action(other, "accept", owner), 200);
		clock.setInstant(START.plus(Duration.ofMinutes(30)));
		problem(action(accepted, "remove", removed), 403, "ACTION_FORBIDDEN");
		var outcome = read(action(accepted, "remove", owner), 200);
		assertThat(outcome.path("interaction").path("closeReason").asText()).isEqualTo("AUTHOR_REMOVED");
		var reopened = outcome.path("publication");
		assertThat(reopened.path("status").asText()).isEqualTo("OPEN");
		assertThat(reopened.path("revision").asInt()).isEqualTo(4);
		assertThat(expiresAt(reopened)).isEqualTo(clock.instant().plus(Duration.ofMinutes(20)));
		assertThat(occupied(first)).isZero();
		assertThat(occupied(second)).isEqualTo(1);
		assertThat(state(waiting, eligible).path("status").asText()).isEqualTo("RECONFIRMATION_REQUIRED");
		assertThat(state(blocked, ineligible).path("closeReason").asText()).isEqualTo("SLOT_FILLED");
		assertThat(jdbc.queryForList("""
				select kind || ':' || recipient_id::text from buddyup.activity_notice where publication_id = ?
				""", String.class, id(publication))).containsExactlyInAnyOrder(
						"PARTICIPANT_REMOVED:" + removed.id(), "APPLICATION_RECONFIRMATION_REQUIRED:" + eligible.id());
		assertThat(jdbc.queryForObject("""
				select actionable_until from buddyup.activity_notice where interaction_id = ? and recipient_id = ?
				""", OffsetDateTime.class, id(waiting), eligible.id()).toInstant()).isEqualTo(expiresAt(reopened));
		problem(action(waiting, "accept", owner), 409, "STATE_CONFLICT");
		problem(action(waiting, "reconfirm", owner), 403, "ACTION_FORBIDDEN");
		assertThat(read(action(waiting, "reconfirm", eligible), 200).path("status").asText()).isEqualTo("PENDING");
		read(action(waiting, "accept", owner), 200);
		assertThat(occupied(first)).isEqualTo(1);
	}

	@Test
	@DisplayName("[reconfirmApplication] Should Reject Reconfirmation - When The Reopened Publication Reaches Its Deadline")
	void shouldRejectReconfirmationWhenTheReopenedPublicationReachesItsDeadline() throws Exception {
		var publication = create(1);
		var position = position(publication, 0);
		var participant = player();
		var candidate = player();
		var accepted = apply(publication, participant, position);
		var waiting = apply(publication, candidate, position);
		read(action(accepted, "accept", owner), 200);
		clock.setInstant(START.plus(Duration.ofMinutes(5)));
		var outcome = read(action(accepted, "leave", participant), 200);
		clock.setInstant(expiresAt(outcome.path("publication")));
		problem(action(waiting, "reconfirm", candidate), 409, "INTERACTION_EXPIRED");
		assertThat(state(waiting, candidate).path("status").asText()).isEqualTo("EXPIRED");
		assertThat(occupied(position)).isZero();
	}

	@Test
	@DisplayName("[leaveAcceptedInteraction] Should Record The Departure Without Reopening - When Thirty Minutes Have Passed")
	void shouldRecordTheDepartureWithoutReopeningWhenThirtyMinutesHavePassed() throws Exception {
		var publication = create(1);
		var position = position(publication, 0);
		var participant = player();
		var candidate = player();
		var accepted = apply(publication, participant, position);
		var waiting = apply(publication, candidate, position);
		read(action(accepted, "accept", owner), 200);
		clock.setInstant(START.plus(Duration.ofMinutes(30)).plusSeconds(1));
		var outcome = read(action(accepted, "leave", participant), 200);
		assertThat(outcome.path("interaction").path("status").asText()).isEqualTo("CLOSED");
		var expired = outcome.path("publication");
		assertThat(expired.path("status").asText()).isEqualTo("EXPIRED");
		assertThat(expired.path("positions").get(0).path("open").asInt()).isZero();
		assertThat(expiresAt(expired)).isEqualTo(expiresAt(publication));
		assertThat(state(waiting, candidate).path("closeReason").asText()).isEqualTo("SLOT_FILLED");
		assertThat(occupied(position)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.activity_notice where publication_id = ?",
				Long.class, id(publication))).isZero();
	}

	@Test
	@DisplayName("[leaveAcceptedInteraction] Should Preserve The New Publication - When The Owner Has Replaced A Full Publication")
	void shouldPreserveTheNewPublicationWhenTheOwnerHasReplacedAFullPublication() throws Exception {
		var publication = create(1);
		var position = position(publication, 0);
		var participant = player();
		var accepted = apply(publication, participant, position);
		read(action(accepted, "accept", owner), 200);
		var replacement = create(1);
		var outcome = read(action(accepted, "leave", participant), 200);
		assertThat(outcome.path("publication").path("status").asText()).isEqualTo("EXPIRED");
		assertThat(occupied(position)).isZero();
		assertThat(read(send("GET", publicationPath(replacement), null, owner), 200)).isEqualTo(replacement);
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

	private UUID publicId(String type, String source, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, type, source, rawId);
	}

	private JsonNode create(int... quantities) throws Exception {
		var positions = java.util.Arrays.stream(quantities).mapToObj(quantity -> Map.of("quantity", quantity)).toList();
		return read(send("POST", PUBLICATIONS, Map.of("kind", "SPOT_GROUP", "gameId", game, "modeId", mode, "positions", positions),
				owner), 201);
	}

	private JsonNode apply(JsonNode publication, Player candidate, UUID... positions) throws Exception {
		var response = send("POST", publicationPath(publication) + "/applications", Map.of("positionIds", List.of(positions)), candidate);
		var application = read(response, 201);
		assertThat(response.headers().firstValue("Location")).contains(interactionPath(application));
		return application;
	}

	private JsonNode state(JsonNode interaction, Player actor) throws Exception {
		return read(send("GET", interactionPath(interaction), null, actor), 200);
	}

	private HttpResponse<String> action(JsonNode interaction, String action, Player actor) throws Exception {
		return send("POST", interactionPath(interaction) + "/" + action, null, actor);
	}

	private int occupied(UUID position) {
		return jdbc.queryForObject("select occupied from buddyup.spot_publication_position where id = ?", Integer.class, position);
	}

	private static UUID id(JsonNode item) {
		return UUID.fromString(item.path("id").asText());
	}

	private static UUID position(JsonNode publication, int index) {
		return id(publication.path("positions").get(index));
	}

	private static String publicationPath(JsonNode publication) {
		return PUBLICATIONS + "/" + id(publication);
	}

	private static String interactionPath(JsonNode interaction) {
		return "/v1/interactions/" + id(interaction);
	}

	private static Instant expiresAt(JsonNode item) {
		return Instant.parse(item.path("expiresAt").asText());
	}

	private JsonNode problem(HttpResponse<String> response, int status, String code) {
		var error = read(response, status);
		assertThat(error.path("code").asText()).isEqualTo(code);
		return error;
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
		TestClock spotApplicationClock() {
			return new TestClock(START);
		}
	}
}
