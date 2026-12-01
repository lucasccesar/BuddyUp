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
class SpotInvitationHttpTest {
	private static final Instant START = Instant.parse("2026-11-30T15:00:00Z");
	private static final String AVAILABILITIES = "/v1/availabilities";
	private static final String INVITATIONS = "/v1/invitations";
	private static final String INTERACTIONS = "/v1/interactions/";
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String PASSWORD = "invitation-test-password";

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
	private UUID otherGame;
	private UUID gameId;
	private UUID otherGameId;
	private UUID mode;
	private String inviter;
	private String player;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		source = "invitation-test-" + UUID.randomUUID();
		game = game("spot-one");
		otherGame = game("spot-two");
		gameId = publicId("games", game);
		otherGameId = publicId("games", otherGame);
		mode = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, false, false, true)
				""", source, mode, game);
		inviter = session();
		player = session();
	}

	@Test
	@DisplayName("[createAvailabilities] Should Create And List By Owner With Effective Expiration - When Several Games Are Selected")
	void shouldCreateAndListByOwnerWithEffectiveExpirationWhenSeveralGamesAreSelected() throws Exception {
		var items = createAvailability(player, gameId, otherGameId);
		assertThat(items.values().stream().map(item -> item.path("gameId").asText()).toList())
				.containsExactly(gameId.toString(), otherGameId.toString());
		String path = AVAILABILITIES + "/" + id(items.get(0));
		assertThat(read(send("GET", path, null, inviter), 200)).isEqualTo(items.get(0));
		assertThat(read(send("GET", AVAILABILITIES, null, inviter), 200).path("items").values()).isEmpty();
		clock.setInstant(START.plus(Duration.ofMinutes(20)));
		var expired = read(send("GET", path, null, player), 200);
		assertThat(expired.path("status").asText()).isEqualTo("EXPIRED");
		assertThat(expired.path("revision").asInt()).isEqualTo(2);
		assertThat(id(createAvailability(player, gameId).get(0))).isNotEqualTo(id(items.get(0)));
		clock.setInstant(START.plus(Duration.ofDays(8)));
		assertThat(read(send("GET", AVAILABILITIES, null, player), 200).path("items").values()).isEmpty();
	}

	@Test
	@DisplayName("[createAvailabilities] Should Keep A Batch Atomic - When An Item Already Exists Or Is Invalid")
	void shouldKeepBatchAtomicWhenItemAlreadyExistsOrIsInvalid() throws Exception {
		var active = createAvailability(player, gameId).get(0);
		assertProblem(send("POST", AVAILABILITIES, availability(otherGameId, gameId), player), 409, "STATE_CONFLICT");
		assertProblem(send("POST", AVAILABILITIES, availability(otherGameId, UUID.randomUUID()), player), 400, "VALIDATION_FAILED");
		assertProblem(send("POST", AVAILABILITIES, availability(otherGameId, otherGameId), player), 400, "VALIDATION_FAILED");
		assertThat(read(send("GET", AVAILABILITIES, null, player), 200).path("items").values()).containsExactly(active);
	}

	@Test
	@DisplayName("[acceptInteraction] Should Honor The Invitation Deadline And Close Other Games - When The Original Availability Has Expired")
	void shouldHonorInvitationDeadlineAndCloseOtherGamesWhenOriginalAvailabilityHasExpired() throws Exception {
		var original = createAvailability(player, gameId).get(0);
		clock.setInstant(START.plusSeconds(600));
		var secondGame = createAvailability(player, otherGameId).get(0);
		var direct = invite(inviter, original, null);
		var other = invite(session(), secondGame, null);
		assertThat(direct.path("publicationId").isNull()).isTrue();
		assertThat(direct.path("positionIds").values()).isEmpty();
		assertThat(Instant.parse(direct.path("expiresAt").asText())).isEqualTo(START.plusSeconds(2400));
		clock.setInstant(START.plusSeconds(1200));
		assertThat(getAvailability(original).path("status").asText()).isEqualTo("EXPIRED");
		assertThat(getInteraction(direct, player).path("status").asText()).isEqualTo("PENDING");
		assertProblem(send("POST", INVITATIONS, invitation(original, null), inviter), 409, "STATE_CONFLICT");
		assertThat(read(send("POST", interaction(direct) + "/accept", null, player), 200).path("status").asText())
				.isEqualTo("ACCEPTED");
		assertThat(getAvailability(original).path("status").asText()).isEqualTo("EXPIRED");
		assertThat(getAvailability(secondGame).path("closeReason").asText()).isEqualTo("INVITATION_ACCEPTED");
		var closed = getInteraction(other, player);
		assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(closed.path("closeReason").asText()).isEqualTo("OTHER_INVITATION_ACCEPTED");
		assertThat(Instant.parse(closed.path("closedAt").asText())).isEqualTo(clock.instant());
		assertThat(jdbc.queryForObject("select status from buddyup.spot_invitation where id = ?", String.class, id(other)))
				.isEqualTo("CLOSED");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Reject At The Exact Deadline - When The Invitation Has Expired")
	void shouldRejectAtExactDeadlineWhenInvitationHasExpired() throws Exception {
		var invite = invite(inviter, createAvailability(player, gameId).get(0), null);
		clock.setInstant(START.plusSeconds(1800));
		var newAvailability = createAvailability(player, gameId).get(0);
		assertProblem(send("POST", interaction(invite) + "/accept", null, player), 409, "INTERACTION_EXPIRED");
		assertThat(getInteraction(invite, player).path("status").asText()).isEqualTo("EXPIRED");
		assertThat(getAvailability(newAvailability).path("status").asText()).isEqualTo("ACTIVE");
	}

	@Test
	@DisplayName("[cancelAvailability] Should Close Only Linked Invitations - When The Owner Cancels One Item")
	void shouldCloseOnlyLinkedInvitationsWhenOwnerCancelsOneItem() throws Exception {
		var items = createAvailability(player, gameId, otherGameId);
		var invite = invite(inviter, items.get(0), null);
		var preserved = invite(inviter, items.get(1), null);
		String path = AVAILABILITIES + "/" + id(items.get(0));
		assertProblem(send("DELETE", path, null, inviter), 403, "ACTION_FORBIDDEN");
		var closed = read(send("DELETE", path, null, player), 200);
		assertThat(closed.path("closeReason").asText()).isEqualTo("PLAYER_CANCELLED");
		assertThat(read(send("DELETE", path, null, player), 200)).isEqualTo(closed);
		assertThat(getInteraction(invite, player).path("closeReason").asText()).isEqualTo("AVAILABILITY_CANCELLED");
		assertProblem(send("POST", interaction(invite) + "/accept", null, player), 409, "STATE_CONFLICT");
		assertThat(getInteraction(preserved, player).path("status").asText()).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("[cancelInteraction] Should Enforce Invitation Visibility And Roles - When Cancelling Or Declining A Pending Invitation")
	void shouldEnforceInvitationVisibilityAndRolesWhenCancellingOrDecliningPendingInvitation() throws Exception {
		var availability = createAvailability(player, gameId).get(0);
		var invite = invite(inviter, availability, null);
		var outsider = session();
		assertProblem(send("GET", interaction(invite), null, outsider), 404, "INTERACTION_NOT_FOUND");
		assertProblem(send("POST", interaction(invite) + "/accept", null, inviter), 403, "ACTION_FORBIDDEN");
		assertProblem(send("POST", interaction(invite) + "/cancel", null, player), 403, "ACTION_FORBIDDEN");
		assertProblem(send("POST", interaction(invite) + "/decline", null, inviter), 403, "ACTION_FORBIDDEN");
		assertProblem(send("POST", INVITATIONS, invitation(availability, null), null), 401, "SESSION_REQUIRED");
		assertThat(read(send("POST", interaction(invite) + "/cancel", null, inviter), 200).path("status").asText())
				.isEqualTo("CANCELLED");
		var another = invite(inviter, availability, null);
		assertThat(read(send("POST", interaction(another) + "/decline", null, player), 200).path("status").asText())
				.isEqualTo("DECLINED");
		assertThat(getAvailability(availability).path("status").asText()).isEqualTo("ACTIVE");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Occupy Exactly One Last Position - When Two Invited Players Accept Together")
	void shouldOccupyExactlyOneLastPositionWhenTwoInvitedPlayersAcceptTogether() throws Exception {
		var publication = createPublication();
		var secondPlayer = session();
		var first = invite(inviter, createAvailability(player, gameId).get(0), publication);
		var second = invite(inviter, createAvailability(secondPlayer, gameId).get(0), publication);
		String pubPath = PUBLICATIONS + "/" + id(publication);
		assertThat(read(send("GET", pubPath, null, inviter), 200)).isEqualTo(publication);
		var outcomes = concurrentAccept(first, player, second, secondPlayer);
		var conflict = outcomes.stream().filter(result -> result.statusCode() == 409).findFirst().orElseThrow();
		var problem = read(conflict, 409);
		assertThat(problem.path("code").asText()).isEqualTo("SLOT_UNAVAILABLE");
		assertThat(problem.path("current").path("status").asText()).isEqualTo("FULL");
		assertThat(problem.path("current").path("revision").asInt()).isEqualTo(2);
		assertThat(problem.path("current").path("openSlots").asInt()).isZero();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.spot_invitation where publication_id = ? and status = 'ACCEPTED'",
				Long.class, id(publication))).isEqualTo(1L);
		assertThat(jdbc.queryForObject("select occupied from buddyup.spot_publication_position where publication_id = ?",
				Integer.class, id(publication))).isEqualTo(1);
	}

	@Test
	@DisplayName("[acceptInteraction] Should Accept Only One Invitation - When A Player Accepts Two Different Invitations Together")
	void shouldAcceptOnlyOneInvitationWhenPlayerAcceptsTwoDifferentInvitationsTogether() throws Exception {
		var item = createAvailability(player, gameId).get(0);
		var first = invite(inviter, item, null);
		var second = invite(session(), item, null);
		concurrentAccept(first, player, second, player);
		assertThat(List.of(getInteraction(first, player).path("status").asText(),
				getInteraction(second, player).path("status").asText())).containsExactlyInAnyOrder("ACCEPTED", "CLOSED");
		assertThat(getAvailability(item).path("closeReason").asText()).isEqualTo("INVITATION_ACCEPTED");
	}

	@Test
	@DisplayName("[acceptInteraction] Should Reject Without Occupying - When The Mode Has Been Disabled Since The Invitation")
	void shouldRejectWithoutOccupyingWhenModeHasBeenDisabledSinceInvitation() throws Exception {
		var publication = createPublication();
		var item = createAvailability(player, gameId).get(0);
		assertProblem(send("POST", INVITATIONS, invitation(item, publication), session()), 403, "ACTION_FORBIDDEN");
		var linked = invite(inviter, item, publication);
		jdbc.update("update buddyup.catalog_game_modes set is_active = false where source_catalog = ? and id = ?", source, mode);
		assertProblem(send("POST", interaction(linked) + "/accept", null, player), 422, "INCOMPATIBLE_REQUIREMENTS");
		assertThat(read(send("GET", PUBLICATIONS + "/" + id(publication), null, inviter), 200)).isEqualTo(publication);
		assertThat(getAvailability(item).path("status").asText()).isEqualTo("ACTIVE");
	}

	@Test
	@DisplayName("[closePublication] Should Close Only Linked Invitations - When The Owner Ends The Publication")
	void shouldCloseOnlyLinkedInvitationsWhenOwnerEndsPublication() throws Exception {
		var publication = createPublication();
		var item = createAvailability(player, gameId).get(0);
		var linked = invite(inviter, item, publication);
		var direct = invite(inviter, item, null);
		read(send("POST", PUBLICATIONS + "/" + id(publication) + "/close", null, inviter), 200);
		var closed = getInteraction(linked, player);
		assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(closed.path("closeReason").asText()).isEqualTo("PUBLICATION_CLOSED");
		assertThat(Instant.parse(closed.path("closedAt").asText())).isEqualTo(clock.instant());
		assertThat(getInteraction(direct, player).path("status").asText()).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("[leaveAcceptedInteraction] Should Reopen The Position And Request Reconfirmation - When A Linked Invitee Leaves")
	void shouldReopenThePositionAndRequestReconfirmationWhenALinkedInviteeLeaves() throws Exception {
		var publication = createPublication();
		var position = id(publication.path("positions").get(0));
		var candidate = session();
		var application = read(send("POST", PUBLICATIONS + "/" + id(publication) + "/applications",
				Map.of("positionIds", List.of(position)), candidate), 201);
		var item = createAvailability(player, gameId).get(0);
		var linked = invite(inviter, item, publication);
		read(send("POST", interaction(linked) + "/accept", null, player), 200);
		assertThat(getInteraction(application, candidate).path("closeReason").asText()).isEqualTo("SLOT_FILLED");
		clock.setInstant(START.plusSeconds(300));
		var outcome = read(send("POST", interaction(linked) + "/leave", null, player), 200);
		assertThat(outcome.path("interaction").path("closeReason").asText()).isEqualTo("PARTICIPANT_LEFT");
		assertThat(outcome.path("publication").path("status").asText()).isEqualTo("OPEN");
		assertThat(outcome.path("publication").path("positions").get(0).path("open").asInt()).isEqualTo(1);
		assertThat(getInteraction(application, candidate).path("status").asText()).isEqualTo("RECONFIRMATION_REQUIRED");
		assertThat(getAvailability(item).path("status").asText()).isEqualTo("CLOSED");
	}

	@Test
	@DisplayName("[removeAcceptedParticipant] Should Record Removal Without A Publication - When An Accepted Invitation Is Direct")
	void shouldRecordRemovalWithoutAPublicationWhenAnAcceptedInvitationIsDirect() throws Exception {
		var item = createAvailability(player, gameId).get(0);
		var direct = invite(inviter, item, null);
		read(send("POST", interaction(direct) + "/accept", null, player), 200);
		var outcome = read(send("POST", interaction(direct) + "/remove", null, inviter), 200);
		assertThat(outcome.path("publication").isNull()).isTrue();
		assertThat(outcome.path("interaction").path("closeReason").asText()).isEqualTo("AUTHOR_REMOVED");
		assertThat(jdbc.queryForObject("""
				select recipient_id from buddyup.activity_notice
				where interaction_id = ? and kind = 'PARTICIPANT_REMOVED' and publication_id is null
				""", UUID.class, id(direct))).isEqualTo(UUID.fromString(direct.path("recipientId").asText()));
	}

	@Test
	@DisplayName("[getInteraction] Should Preserve Publication Closure - When The Linked Publication Expires First")
	void shouldPreservePublicationClosureWhenLinkedPublicationExpiresFirst() throws Exception {
		var publication = createPublication();
		var item = createAvailability(player, gameId).get(0);
		var linked = invite(inviter, item, publication);
		clock.setInstant(START.plusSeconds(1200));
		var closed = getInteraction(linked, player);
		assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(closed.path("closeReason").asText()).isEqualTo("PUBLICATION_CLOSED");
		assertThat(Instant.parse(closed.path("closedAt").asText())).isEqualTo(clock.instant());
		assertProblem(send("POST", interaction(linked) + "/accept", null, player), 409, "STATE_CONFLICT");
		clock.setInstant(START.plusSeconds(1800));
		assertThat(getInteraction(linked, player)).isEqualTo(closed);
	}

	private List<HttpResponse<String>> concurrentAccept(JsonNode first, String firstPlayer, JsonNode second, String secondPlayer)
			throws Exception {
		var firstResult = http.sendAsync(request("POST", interaction(first) + "/accept", null, firstPlayer),
				HttpResponse.BodyHandlers.ofString());
		var secondResult = http.sendAsync(request("POST", interaction(second) + "/accept", null, secondPlayer),
				HttpResponse.BodyHandlers.ofString());
		var outcomes = List.of(firstResult.get(20, TimeUnit.SECONDS), secondResult.get(20, TimeUnit.SECONDS));
		assertThat(outcomes).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
		return outcomes;
	}

	private JsonNode createAvailability(String token, UUID... games) throws Exception {
		return read(send("POST", AVAILABILITIES, availability(games), token), 201).path("items");
	}

	private Map<String, Object> availability(UUID... games) {
		return Map.of("kind", "SPOT_PLAYER", "gameIds", List.of(games));
	}

	private JsonNode createPublication() throws Exception {
		return read(send("POST", PUBLICATIONS, Map.of("kind", "SPOT_GROUP", "gameId", gameId,
				"modeId", publicId("game_modes", mode), "positions", List.of(Map.of("quantity", 1))), inviter), 201);
	}

	private JsonNode invite(String sender, JsonNode item, JsonNode publication) throws Exception {
		var response = send("POST", INVITATIONS, invitation(item, publication), sender);
		var invite = read(response, 201);
		assertThat(response.headers().firstValue("Location")).contains(interaction(invite));
		assertThat(invite.path("status").asText()).isEqualTo("PENDING");
		assertThat(invite.path("gameId")).isEqualTo(item.path("gameId"));
		return invite;
	}

	private Map<String, Object> invitation(JsonNode item, JsonNode publication) {
		if (publication == null) return Map.of("kind", "SPOT", "availabilityId", id(item), "gameId", item.path("gameId").asText());
		return Map.of("kind", "SPOT", "availabilityId", id(item), "gameId", item.path("gameId").asText(),
				"publicationId", id(publication), "positionId", id(publication.path("positions").get(0)));
	}

	private JsonNode getAvailability(JsonNode item) throws Exception {
		return read(send("GET", AVAILABILITIES + "/" + id(item), null, player), 200);
	}

	private JsonNode getInteraction(JsonNode invite, String session) throws Exception {
		return read(send("GET", interaction(invite), null, session), 200);
	}

	private String interaction(JsonNode invite) {
		return INTERACTIONS + id(invite);
	}

	private UUID id(JsonNode view) {
		return UUID.fromString(view.path("id").asText());
	}

	private UUID game(String slug) {
		var id = UUID.randomUUID();
		jdbc.update("insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active) values (?, ?, ?, ?, true)",
				source, id, slug, slug);
		return id;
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
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		return read(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", email, "password", PASSWORD,
				"rememberMe", true), null),
				200).path("sessionToken").asText();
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

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock invitationClock() {
			return new TestClock(START);
		}
	}
}
