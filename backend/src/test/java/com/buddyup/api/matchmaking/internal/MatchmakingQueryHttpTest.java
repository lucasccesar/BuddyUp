package com.buddyup.api.matchmaking.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
class MatchmakingQueryHttpTest {
	private static final String HOME = "/v1/matchmaking/home";
	private static final String DISCOVERY = "/v1/matchmaking/discovery";
	private static final String ACTIVITIES = "/v1/matchmaking/activities";
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String AVAILABILITIES = "/v1/availabilities";
	private static final String INTERACTIONS = "/v1/interactions/";
	private static final String PASSWORD = "matchmaking-query-test-password";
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
	private String source;
	private Game game;
	private Player viewer;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		source = "matchmaking-query-" + UUID.randomUUID();
		game = game("main");
		viewer = player("pt-BR");
	}

	@Test
	@DisplayName("[searchDiscovery] Should Match Any Requested Language And Page Without Repeating Items - When Creation Times Tie")
	void shouldMatchAnyRequestedLanguageAndPageWithoutRepeatingItemsWhenCreationTimesTie() throws Exception {
		var portuguese = player("pt-BR");
		var english = player("en-US");
		var bilingual = player("pt-BR", "en-US");
		var otherGame = game("other");
		var first = publication(portuguese, game, "SPOT_GROUP");
		var second = publication(english, game, "SPOT_GROUP");
		var third = publication(bilingual, game, "SPOT_GROUP");
		publication(player("fr-FR"), game, "SPOT_GROUP");
		publication(portuguese, otherGame, "SPOT_GROUP");
		publication(viewer, game, "SPOT_GROUP");
		var route = DISCOVERY + "?kind=SPOT_GROUP&gameId=" + game.id() + "&languages=PT-br,EN-us&limit=1";
		var page = get(route, viewer);
		var ids = new ArrayList<String>();
		ids.addAll(ids(page));
		for (int index = 0; index < 2; index++) {
			assertThat(page.path("nextCursor").asText()).isNotBlank();
			page = get(route + "&cursor=" + page.path("nextCursor").asText(), viewer);
			assertThat(page.path("items").size()).isEqualTo(1);
			ids.addAll(ids(page));
		}
		assertThat(ids).containsExactlyInAnyOrder(id(first), id(second), id(third));
		assertThat(page.path("nextCursor").isNull()).isTrue();
		assertProblem(send("GET", DISCOVERY + "?kind=SPOT_GROUP&languages=en_US", null, viewer), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", DISCOVERY + "?kind=SPOT_GROUP&cursor=invalid", null, viewer), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", DISCOVERY + "?kind=SPOT_GROUP&limit=101", null, viewer), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", DISCOVERY, null, viewer), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", route, null, null), 401, "SESSION_REQUIRED");
	}

	@Test
	@DisplayName("[searchDiscovery] Should Hide Blocked Items From Search And Detail - When Either Player Blocks The Other")
	void shouldHideBlockedItemsFromSearchAndDetailWhenEitherPlayerBlocksTheOther() throws Exception {
		var visible = player("pt-BR");
		var blocked = player("pt-BR");
		var blocker = player("pt-BR");
		var visibleSpot = publication(visible, game, "SPOT_GROUP");
		var blockedSpot = publication(blocked, game, "SPOT_GROUP");
		var blockerAvailability = availability(blocker, game, "RECURRING_PLAYER");
		var viewerAvailability = availability(viewer, game, "RECURRING_PLAYER");
		block(viewer, blocked);
		block(blocker, viewer);
		var search = DISCOVERY + "?kind=SPOT_GROUP&gameId=" + game.id() + "&limit=1";
		var page = get(search, viewer);
		assertThat(ids(page)).containsExactly(id(visibleSpot));
		assertThat(page.path("nextCursor").isNull()).isTrue();
		assertThat(ids(get(DISCOVERY + "?kind=RECURRING_PLAYER&gameId=" + game.id(), viewer))).isEmpty();
		assertProblem(send("GET", PUBLICATIONS + "/" + id(blockedSpot), null, viewer), 404, "PUBLICATION_NOT_FOUND");
		assertProblem(send("GET", AVAILABILITIES + "/" + id(blockerAvailability), null, viewer), 404, "AVAILABILITY_NOT_FOUND");
		assertProblem(send("GET", AVAILABILITIES + "/" + id(viewerAvailability), null, blocker), 404, "AVAILABILITY_NOT_FOUND");
		assertThat(id(get(PUBLICATIONS + "/" + id(blockedSpot), blocked))).isEqualTo(id(blockedSpot));
	}

	@Test
	@DisplayName("[getHomeSummary] Should Count All Four Flows Only For Profile Games - When Other Games Have Discoverable Items")
	void shouldCountAllFourFlowsOnlyForProfileGamesWhenOtherGamesHaveDiscoverableItems() throws Exception {
		var otherGame = game("other");
		var emptyGame = game("empty");
		var inactiveGame = game("inactive");
		addGame(viewer, game);
		addGame(viewer, emptyGame);
		addGame(viewer, inactiveGame);
		var visible = player("pt-BR");
		var hidden = player("pt-BR");
		publication(visible, game, "SPOT_GROUP");
		publication(visible, game, "RECURRING_RECRUITMENT");
		availability(visible, game, "SPOT_PLAYER");
		availability(visible, game, "RECURRING_PLAYER");
		availability(visible, otherGame, "RECURRING_PLAYER");
		publication(viewer, game, "SPOT_GROUP");
		publication(hidden, game, "SPOT_GROUP");
		block(hidden, viewer);
		jdbc.update("update buddyup.catalog_games set is_active = false where source_catalog = ? and id = ?",
				source, inactiveGame.rawId());
		var games = get(HOME, viewer).path("games").values();
		assertThat(games.stream().map(item -> item.path("gameId").asText()))
				.containsExactlyInAnyOrder(game.id().toString(), emptyGame.id().toString());
		for (var item : games) {
			int count = item.path("gameId").asText().equals(game.id().toString()) ? 1 : 0;
			assertThat(item.path("spotGroups").asInt()).isEqualTo(count);
			assertThat(item.path("spotPlayers").asInt()).isEqualTo(count);
			assertThat(item.path("recurringRecruitments").asInt()).isEqualTo(count);
			assertThat(item.path("recurringPlayers").asInt()).isEqualTo(count);
		}
		clock.setInstant(START.plus(Duration.ofMinutes(20)));
		assertThat(ids(get(DISCOVERY + "?kind=SPOT_GROUP&gameId=" + game.id(), viewer))).isEmpty();
		assertThat(get(HOME, visible).path("games").size()).isZero();
	}

	@Test
	@DisplayName("[listOwnActivities] Should Page Through All Related Kinds - When Every Activity Shares The Same Creation Time")
	void shouldPageThroughAllRelatedKindsWhenEveryActivitySharesTheSameCreationTime() throws Exception {
		var other = player("en-US");
		var spot = publication(viewer, game, "SPOT_GROUP");
		var recurring = publication(viewer, game, "RECURRING_RECRUITMENT");
		availability(viewer, game, "SPOT_PLAYER");
		availability(viewer, game, "RECURRING_PLAYER");
		var spotAvailable = availability(other, game, "SPOT_PLAYER");
		var recurringAvailable = availability(other, game, "RECURRING_PLAYER");
		application(other, spot);
		application(other, recurring);
		invitation(viewer, spotAvailable, null);
		invitation(viewer, recurringAvailable, recurring);
		var page = get(ACTIVITIES + "?limit=3", viewer);
		var kinds = new ArrayList<String>();
		for (int index = 0; index < 3; index++) {
			kinds.addAll(page.path("items").values().stream().map(item -> item.path("kind").asText()).toList());
			if (index < 2) {
				assertThat(page.path("nextCursor").asText()).isNotBlank();
				page = get(ACTIVITIES + "?limit=3&cursor=" + page.path("nextCursor").asText(), viewer);
			}
		}
		assertThat(page.path("nextCursor").isNull()).isTrue();
		assertThat(kinds).containsExactlyInAnyOrder("SPOT_GROUP", "RECURRING_RECRUITMENT", "SPOT_PLAYER", "RECURRING_PLAYER",
				"SPOT_APPLICATION", "RECURRING_APPLICATION", "SPOT_INVITATION", "RECURRING_INVITATION");
		assertThat(ids(get(ACTIVITIES, player("en-US")))).isEmpty();
	}

	@Test
	@DisplayName("[listOwnActivities] Should Hide Final Activities At Seven Days - When Closure And Expiration Happened At Different Times")
	void shouldHideFinalActivitiesAtSevenDaysWhenClosureAndExpirationHappenedAtDifferentTimes() throws Exception {
		var participant = player("en-US");
		var publication = publication(viewer, game, "SPOT_GROUP");
		var available = availability(participant, game, "SPOT_PLAYER");
		var invitation = invitation(viewer, available, null);
		clock.setInstant(START.plus(Duration.ofMinutes(5)));
		read(send("POST", PUBLICATIONS + "/" + id(publication) + "/close", null, viewer), 200);
		read(send("POST", INTERACTIONS + id(invitation) + "/decline", null, participant), 200);
		var endedAt = clock.instant();
		assertThat(get(INTERACTIONS + id(invitation), participant).has("closedAt")).isFalse();
		clock.setInstant(endedAt.plus(Duration.ofDays(7)).minusSeconds(1));
		var viewerItems = get(ACTIVITIES, viewer).path("items").values();
		assertThat(viewerItems.stream().map(MatchmakingQueryHttpTest::id)).containsExactlyInAnyOrder(id(publication), id(invitation));
		assertThat(viewerItems.stream().map(item -> Instant.parse(item.path("finishedAt").asText())))
				.containsOnly(endedAt);
		clock.setInstant(endedAt.plus(Duration.ofDays(7)));
		assertThat(ids(get(ACTIVITIES, viewer))).isEmpty();
		var participantItems = get(ACTIVITIES, participant).path("items");
		assertThat(participantItems.size()).isEqualTo(1);
		assertThat(id(participantItems.get(0))).isEqualTo(id(available));
		assertThat(participantItems.get(0).path("status").asText()).isEqualTo("EXPIRED");
		clock.setInstant(START.plus(Duration.ofMinutes(20)).plus(Duration.ofDays(7)));
		assertThat(ids(get(ACTIVITIES, participant))).isEmpty();
	}

	private Player player(String... languages) throws Exception {
		var id = UUID.randomUUID();
		var email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id,email_normalized,email_verified_at,password_hash,state,created_at)
				values (?,?,?,?,'ACTIVE',?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		jdbc.update("""
				insert into buddyup.player_profile (account_id,display_name,nickname,nickname_key,country_or_region_code)
				values (?,'Query Tester',?,?,'BR')
				""", id, id.toString(), id.toString());
		jdbc.batchUpdate("insert into buddyup.profile_language (profile_id,language_code) values (?,?)",
				List.of(languages).stream().map(language -> new Object[] {id, language}).toList());
		var session = read(send("POST", "/v1/auth/login",
				Map.of("client", "MOBILE", "email", email, "password", PASSWORD, "rememberMe", true), null), 200);
		return new Player(id, session.path("sessionToken").asText());
	}

	private Game game(String slug) {
		var rawGame = UUID.randomUUID();
		var rawMode = UUID.randomUUID();
		jdbc.update("insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active) values (?,?,?,?,true)",
				source, rawGame, slug, slug);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,'Casual','casual',5,false,false,true)
				""", source, rawMode, rawGame);
		return new Game(rawGame, publicId("games", rawGame), publicId("game_modes", rawMode));
	}

	private UUID publicId(String type, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, type, source, rawId);
	}

	private void addGame(Player player, Game added) {
		jdbc.update("""
				insert into buddyup.player_game_profile (id,account_id,source_catalog,game_id,created_at,updated_at)
				values (?,?,?,?,now(),now())
				""", UUID.randomUUID(), player.id(), source, added.rawId());
	}

	private void block(Player blocker, Player blocked) {
		jdbc.update("insert into buddyup.account_block (blocker_id,blocked_id,created_at) values (?,?,?)",
				blocker.id(), blocked.id(), OffsetDateTime.now(clock));
	}

	private JsonNode publication(Player owner, Game target, String kind) throws Exception {
		return read(send("POST", PUBLICATIONS, Map.of("kind", kind, "gameId", target.id(), "modeId", target.modeId(),
				"positions", List.of(Map.of("quantity", 1))), owner), 201);
	}

	private JsonNode availability(Player owner, Game target, String kind) throws Exception {
		return read(send("POST", AVAILABILITIES, Map.of("kind", kind, "gameIds", List.of(target.id())), owner), 201)
				.path("items").get(0);
	}

	private void application(Player candidate, JsonNode publication) throws Exception {
		read(send("POST", PUBLICATIONS + "/" + id(publication) + "/applications",
				Map.of("positionIds", List.of(id(publication.path("positions").get(0)))), candidate), 201);
	}

	private JsonNode invitation(Player sender, JsonNode availability, JsonNode linked) throws Exception {
		var request = linked == null
				? Map.of("kind", "SPOT", "availabilityId", id(availability), "gameId", availability.path("gameId").asText())
				: Map.of("kind", "RECURRING", "availabilityId", id(availability), "gameId", availability.path("gameId").asText(),
						"publicationId", id(linked), "positionId", id(linked.path("positions").get(0)));
		return read(send("POST", "/v1/invitations", request, sender), 201);
	}

	private static String id(JsonNode item) {
		return item.path("id").asText();
	}

	private static List<String> ids(JsonNode page) {
		return page.path("items").values().stream().map(MatchmakingQueryHttpTest::id).toList();
	}

	private JsonNode get(String path, Player player) throws Exception {
		var response = send("GET", path, null, player);
		assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
		return read(response, 200);
	}

	private void assertProblem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
	}

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private HttpResponse<String> send(String method, String path, Object body, Player actor) throws Exception {
		var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		if (actor != null) builder.header("Authorization", "Bearer " + actor.token());
		if (body != null) builder.header("Content-Type", "application/json");
		var payload = body == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
		return http.send(builder.method(method, payload).build(), HttpResponse.BodyHandlers.ofString());
	}

	private record Player(UUID id, String token) {}
	private record Game(UUID rawId, UUID id, UUID modeId) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock matchmakingQueryClock() {
			return new TestClock(START);
		}
	}
}
