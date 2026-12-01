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
class RecurringInvitationHttpTest {
	private static final Instant START = Instant.parse("2026-11-30T15:00:00Z");
	private static final String AVAILABILITIES = "/v1/availabilities";
	private static final String INVITATIONS = "/v1/invitations";
	private static final String INTERACTIONS = "/v1/interactions/";
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String PASSWORD = "recurring-invitation-test-password";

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
	private Game game;
	private Game otherGame;
	private String owner;
	private String recipient;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		source = "recurring-invitation-test-" + UUID.randomUUID();
		game = game("first-game");
		otherGame = game("other-game");
		owner = session();
		recipient = session();
	}

	@Test
	@DisplayName("[listOwnAvailabilities] Should Keep Both Flows And Their Deadlines - When The Player Searches For The Same Game")
	void shouldKeepBothFlowsAndTheirDeadlinesWhenPlayerSearchesForSameGame() throws Exception {
		var team = availability("RECURRING_PLAYER", game, otherGame);
		var spot = availability("SPOT_PLAYER", game).get(0);
		assertThat(expiresAt(team.get(0))).isEqualTo(START.plus(Duration.ofDays(7)));
		assertThat(expiresAt(team.get(1))).isEqualTo(START.plus(Duration.ofDays(7)));
		assertThat(expiresAt(spot)).isEqualTo(START.plus(Duration.ofMinutes(20)));
		assertThat(list("?kind=RECURRING_PLAYER", recipient).values()).containsExactlyInAnyOrderElementsOf(team.values());
		assertThat(list("?kind=SPOT_PLAYER", recipient).values()).containsExactly(spot);
		assertThat(list("", recipient).values()).containsExactlyInAnyOrder(team.get(0), team.get(1), spot);
		assertThat(list("", owner).values()).isEmpty();
		assertProblem(send("POST", AVAILABILITIES, Map.of("kind", "RECURRING_PLAYER", "gameIds", List.of(game.id())),
				recipient), 409, "STATE_CONFLICT");
	}

	@Test
	@DisplayName("[createInvitation] Should Require An Owned Recruiting Position - When Sending A Recurring Invitation")
	void shouldRequireOwnedRecruitingPositionWhenSendingRecurringInvitation() throws Exception {
		var search = availability("RECURRING_PLAYER", game, otherGame);
		var publication = publication(owner, game, "RECURRING_RECRUITMENT");
		var spot = publication(owner, game, "SPOT_GROUP");
		assertProblem(send("POST", INVITATIONS, invitation(search.get(0), publication), null), 401, "SESSION_REQUIRED");
		assertProblem(send("POST", INVITATIONS, Map.of("kind", "RECURRING", "gameId", game.id(),
				"availabilityId", id(search.get(0))), owner), 400, "VALIDATION_FAILED");
		assertProblem(send("POST", INVITATIONS, invitation(search.get(0), spot), owner), 404, "PUBLICATION_NOT_FOUND");
		assertProblem(send("POST", INVITATIONS, invitation(search.get(1), publication), owner), 400, "VALIDATION_FAILED");
		assertProblem(send("POST", INVITATIONS, invitation(search.get(0), publication), session()), 403, "ACTION_FORBIDDEN");
		var invite = invite(owner, search.get(0), publication);
		assertThat(expiresAt(invite)).isEqualTo(START.plus(Duration.ofDays(3)));
		assertThat(invite.path("positionIds").get(0)).isEqualTo(publication.path("positions").get(0).path("id"));
		assertThat(getPublication(publication)).isEqualTo(publication);
		assertProblem(send("GET", interaction(invite), null, session()), 404, "INTERACTION_NOT_FOUND");
		assertProblem(send("POST", interaction(invite) + "/accept", null, owner), 403, "ACTION_FORBIDDEN");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Preserve Other Searches And Invitations - When The Same Player Accepts Twice In One Game")
	void shouldPreserveOtherSearchesAndInvitationsWhenSamePlayerAcceptsTwiceInOneGame() throws Exception {
		var secondOwner = session();
		var search = availability("RECURRING_PLAYER", game, otherGame);
		var spot = availability("SPOT_PLAYER", game).get(0);
		var firstPublication = publication(owner, game, "RECURRING_RECRUITMENT");
		var secondPublication = publication(secondOwner, game, "RECURRING_RECRUITMENT");
		var first = invite(owner, search.get(0), firstPublication);
		var second = invite(secondOwner, search.get(0), secondPublication);
		var other = invite(owner, search.get(1), publication(owner, otherGame, "RECURRING_RECRUITMENT"));
		var direct = read(send("POST", INVITATIONS, Map.of("kind", "SPOT", "gameId", game.id(),
				"availabilityId", id(spot)), owner), 201);
		var outcomes = acceptConcurrently(first, recipient, second, recipient);
		assertProblem(outcomes.stream().filter(response -> response.statusCode() == 409).findFirst().orElseThrow(),
				409, "STATE_CONFLICT");
		assertThat(List.of(getInteraction(first).path("status").asText(), getInteraction(second).path("status").asText()))
				.containsExactlyInAnyOrder("ACCEPTED", "CLOSED");
		assertThat(jdbc.queryForObject("""
				select sum(occupied) from buddyup.recruitment_publication_position where publication_id in (?, ?)
				""", Long.class, id(firstPublication), id(secondPublication))).isEqualTo(1L);
		assertThat(getAvailability(search.get(0)).path("closeReason").asText()).isEqualTo("INVITATION_ACCEPTED");
		assertThat(getAvailability(search.get(1)).path("status").asText()).isEqualTo("ACTIVE");
		assertThat(getInteraction(other).path("status").asText()).isEqualTo("PENDING");
		assertThat(getAvailability(spot).path("status").asText()).isEqualTo("ACTIVE");
		assertThat(getInteraction(direct).path("status").asText()).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Occupy Exactly One Slot - When Different Players Accept The Last Position Together")
	void shouldOccupyExactlyOneSlotWhenDifferentPlayersAcceptLastPositionTogether() throws Exception {
		var publication = publication(owner, game, "RECURRING_RECRUITMENT");
		var search = availability("RECURRING_PLAYER", game).get(0);
		var secondRecipient = session();
		var otherSearch = availabilityFor(secondRecipient, "RECURRING_PLAYER", game).get(0);
		var first = invite(owner, search, publication);
		var second = invite(owner, otherSearch, publication);
		var outcomes = acceptConcurrently(first, recipient, second, secondRecipient);
		var conflict = read(outcomes.stream().filter(response -> response.statusCode() == 409).findFirst().orElseThrow(), 409);
		assertThat(conflict.path("code").asText()).isEqualTo("SLOT_UNAVAILABLE");
		assertThat(conflict.path("current").path("status").asText()).isEqualTo("FULL");
		assertThat(jdbc.queryForObject("select occupied from buddyup.recruitment_publication_position where publication_id = ?",
				Integer.class, id(publication))).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.recruitment_invitation where publication_id = ? and status = 'ACCEPTED'",
				Long.class, id(publication))).isEqualTo(1L);
		assertThat(List.of(getAvailability(search).path("status").asText(), getAvailability(otherSearch).path("status").asText()))
				.containsExactlyInAnyOrder("ACTIVE", "CLOSED");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Close Only The Same Game - When The Original Search Has Expired And The Player Reopens It")
	void shouldCloseOnlySameGameWhenOriginalSearchHasExpiredAndPlayerReopensIt() throws Exception {
		var original = availability("RECURRING_PLAYER", game).get(0);
		clock.setInstant(START.plus(Duration.ofDays(6)));
		var otherSearch = availability("RECURRING_PLAYER", otherGame).get(0);
		var originalInvite = invite(owner, original, publication(owner, game, "RECURRING_RECRUITMENT"));
		clock.setInstant(START.plus(Duration.ofDays(7)));
		assertThat(getAvailability(original).path("status").asText()).isEqualTo("EXPIRED");
		assertThat(getInteraction(originalInvite).path("status").asText()).isEqualTo("PENDING");
		var newSearch = availability("RECURRING_PLAYER", game).get(0);
		var secondOwner = session();
		var otherInvite = invite(secondOwner, newSearch, publication(secondOwner, game, "RECURRING_RECRUITMENT"));
		assertThat(read(send("POST", interaction(originalInvite) + "/accept", null, recipient), 200).path("status").asText())
				.isEqualTo("ACCEPTED");
		assertThat(getAvailability(original).path("status").asText()).isEqualTo("EXPIRED");
		assertThat(getAvailability(newSearch).path("closeReason").asText()).isEqualTo("INVITATION_ACCEPTED");
		assertThat(getInteraction(otherInvite).path("closeReason").asText()).isEqualTo("OTHER_INVITATION_ACCEPTED");
		assertThat(getAvailability(otherSearch).path("status").asText()).isEqualTo("ACTIVE");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Reject At The Exact Deadline - When Three Days Have Elapsed")
	void shouldRejectAtExactDeadlineWhenThreeDaysHaveElapsed() throws Exception {
		var search = availability("RECURRING_PLAYER", game).get(0);
		var publication = publication(owner, game, "RECURRING_RECRUITMENT");
		var invite = invite(owner, search, publication);
		clock.setInstant(expiresAt(invite));
		assertThat(getInteraction(invite).path("status").asText()).isEqualTo("EXPIRED");
		assertProblem(send("POST", interaction(invite) + "/accept", null, recipient), 409, "INTERACTION_EXPIRED");
		assertThat(getAvailability(search).path("status").asText()).isEqualTo("ACTIVE");
		assertThat(getPublication(publication)).isEqualTo(publication);
	}

	@Test
	@DisplayName("[createInvitation] Should Cap The Deadline And Preserve Expiry - When The Listing Expires And Reopens")
	void shouldCapDeadlineAndPreserveExpiryWhenListingExpiresAndReopens() throws Exception {
		var publication = publication(owner, game, "RECURRING_RECRUITMENT");
		clock.setInstant(START.plus(Duration.ofDays(6)));
		var invite = invite(owner, availability("RECURRING_PLAYER", game).get(0), publication);
		assertThat(expiresAt(invite)).isEqualTo(expiresAt(publication));
		clock.setInstant(expiresAt(publication));
		read(send("POST", PUBLICATIONS + "/" + id(publication) + "/reopen", null, owner), 200);
		assertThat(getInteraction(invite).path("status").asText()).isEqualTo("EXPIRED");
		assertProblem(send("POST", interaction(invite) + "/accept", null, recipient), 409, "INTERACTION_EXPIRED");
	}

	@Test
	@DisplayName("[cancelAvailability] Should Close Pending Links Only - When A Search Or Its Publication Is Closed")
	void shouldClosePendingLinksOnlyWhenSearchOrItsPublicationIsClosed() throws Exception {
		var search = availability("RECURRING_PLAYER", game, otherGame);
		var first = invite(owner, search.get(0), publication(owner, game, "RECURRING_RECRUITMENT"));
		var publication = publication(owner, otherGame, "RECURRING_RECRUITMENT");
		var other = invite(owner, search.get(1), publication);
		read(send("DELETE", AVAILABILITIES + "/" + id(search.get(0)), null, recipient), 200);
		assertThat(getInteraction(first).path("closeReason").asText()).isEqualTo("AVAILABILITY_CANCELLED");
		assertThat(getInteraction(other).path("status").asText()).isEqualTo("PENDING");
		read(send("POST", PUBLICATIONS + "/" + id(publication) + "/close", null, owner), 200);
		assertThat(getInteraction(other).path("closeReason").asText()).isEqualTo("PUBLICATION_CLOSED");
		assertThat(getAvailability(search.get(1)).path("status").asText()).isEqualTo("ACTIVE");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Preserve Only Eligible Alternatives - When An Invitation Fills One Recruiting Position")
	void shouldPreserveOnlyEligibleAlternativesWhenInvitationFillsOneRecruitingPosition() throws Exception {
		var publication = publication(owner, game, "RECURRING_RECRUITMENT", 1, 1);
		var first = id(publication.path("positions").get(0));
		var second = id(publication.path("positions").get(1));
		var affected = apply(publication, session(), first);
		var flexible = apply(publication, session(), first, second);
		var invite = invite(owner, availability("RECURRING_PLAYER", game).get(0), publication);
		read(send("POST", interaction(invite) + "/accept", null, recipient), 200);
		assertThat(read(send("GET", interaction(affected), null, owner), 200).path("closeReason").asText()).isEqualTo("SLOT_FILLED");
		assertThat(read(send("GET", interaction(flexible), null, owner), 200).path("status").asText()).isEqualTo("PENDING");
		assertThat(getPublication(publication).path("positions").get(1).path("open").asInt()).isEqualTo(1);
	}

	private List<HttpResponse<String>> acceptConcurrently(JsonNode first, String firstRecipient, JsonNode second, String secondRecipient)
			throws Exception {
		var firstResponse = http.sendAsync(request("POST", interaction(first) + "/accept", null, firstRecipient),
				HttpResponse.BodyHandlers.ofString());
		var secondResponse = http.sendAsync(request("POST", interaction(second) + "/accept", null, secondRecipient),
				HttpResponse.BodyHandlers.ofString());
		var outcomes = List.of(firstResponse.get(20, TimeUnit.SECONDS), secondResponse.get(20, TimeUnit.SECONDS));
		assertThat(outcomes).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
		return outcomes;
	}

	private JsonNode availability(String kind, Game... games) throws Exception {
		return availabilityFor(recipient, kind, games);
	}

	private JsonNode availabilityFor(String player, String kind, Game... games) throws Exception {
		var ids = List.of(games).stream().map(Game::id).toList();
		return read(send("POST", AVAILABILITIES, Map.of("kind", kind, "gameIds", ids), player), 201).path("items");
	}

	private JsonNode list(String filter, String actor) throws Exception {
		return read(send("GET", AVAILABILITIES + filter, null, actor), 200).path("items");
	}

	private JsonNode publication(String author, Game game, String kind, Integer... quantities) throws Exception {
		var positions = (quantities.length == 0 ? List.of(1) : List.of(quantities)).stream()
				.map(quantity -> Map.of("quantity", quantity)).toList();
		return read(send("POST", PUBLICATIONS, Map.of("kind", kind, "gameId", game.id(), "modeId", game.mode(),
				"positions", positions), author), 201);
	}

	private JsonNode apply(JsonNode publication, String applicant, UUID... positions) throws Exception {
		return read(send("POST", PUBLICATIONS + "/" + id(publication) + "/applications",
				Map.of("positionIds", List.of(positions)), applicant), 201);
	}

	private Map<String, Object> invitation(JsonNode search, JsonNode publication) {
		return Map.of("kind", "RECURRING", "availabilityId", id(search), "gameId", search.path("gameId").asText(),
				"publicationId", id(publication), "positionId", id(publication.path("positions").get(0)));
	}

	private JsonNode invite(String author, JsonNode search, JsonNode publication) throws Exception {
		var response = send("POST", INVITATIONS, invitation(search, publication), author);
		var invite = read(response, 201);
		assertThat(response.headers().firstValue("Location")).contains(interaction(invite));
		assertThat(invite.path("kind").asText()).isEqualTo("RECURRING_INVITATION");
		assertThat(invite.path("status").asText()).isEqualTo("PENDING");
		return invite;
	}

	private JsonNode getAvailability(JsonNode search) throws Exception {
		return read(send("GET", AVAILABILITIES + "/" + id(search), null, recipient), 200);
	}

	private JsonNode getPublication(JsonNode publication) throws Exception {
		return read(send("GET", PUBLICATIONS + "/" + id(publication), null, recipient), 200);
	}

	private JsonNode getInteraction(JsonNode invite) throws Exception {
		return read(send("GET", interaction(invite), null, recipient), 200);
	}

	private String interaction(JsonNode result) {
		return INTERACTIONS + id(result);
	}

	private UUID id(JsonNode result) {
		return UUID.fromString(result.path("id").asText());
	}

	private Instant expiresAt(JsonNode result) {
		return Instant.parse(result.path("expiresAt").asText());
	}

	private Game game(String slug) {
		var game = UUID.randomUUID();
		var mode = UUID.randomUUID();
		jdbc.update("insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active) values (?,?,?,?,true)",
				source, game, slug, slug);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,'Casual','casual',5,false,false,true)
				""", source, mode, game);
		return new Game(publicId("games", game), publicId("game_modes", mode));
	}

	private UUID publicId(String type, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid", UUID.class,
				type, source, rawId);
	}

	private String session() throws Exception {
		var id = UUID.randomUUID();
		var email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id,email_normalized,email_verified_at,password_hash,state,created_at)
				values (?,?,?,?,'ACTIVE',?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		var login = Map.of("client", "MOBILE", "email", email, "password", PASSWORD, "rememberMe", true);
		return read(send("POST", "/v1/auth/login", login, null), 200).path("sessionToken").asText();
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

	private HttpResponse<String> send(String method, String path, Object body, String token) throws Exception {
		return http.send(request(method, path, body, token), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest request(String method, String path, Object body, String token) {
		var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		if (token != null) builder.header("Authorization", "Bearer " + token);
		if (body == null) return builder.method(method, HttpRequest.BodyPublishers.noBody()).build();
		return builder.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
	}

	private record Game(UUID id, UUID mode) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock recurringInvitationClock() {
			return new TestClock(START);
		}
	}
}
