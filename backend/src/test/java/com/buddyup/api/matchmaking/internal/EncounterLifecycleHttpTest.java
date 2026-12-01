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
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-registration-key-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test",
		"buddyup.tasks.poll-ms=100"})
class EncounterLifecycleHttpTest {
	private static final String PASSWORD = "encounter-lifecycle-test-password";
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String AVAILABILITIES = "/v1/availabilities";
	private static final Instant START = Instant.parse("2026-12-01T14:00:00Z");
	private static final Duration WEEK = Duration.ofDays(7);

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired TestClock clock;
	@Autowired EncounterLifecycle lifecycle;

	private final HttpClient http = HttpClient.newHttpClient();
	private String source;
	private Game game;
	private Player owner;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		source = "lifecycle-" + UUID.randomUUID();
		game = game("main");
		owner = player();
	}

	@Test
	@DisplayName("[renewAvailability] Should Preserve Remaining Time And Remind Once Per Cycle - When A Spot Availability Is Renewed")
	void shouldPreserveRemainingTimeAndRemindOncePerCycleWhenASpotAvailabilityIsRenewed() throws Exception {
		var item = availability(owner, game, "SPOT_PLAYER");
		var path = AVAILABILITIES + "/" + id(item);
		var deadline = START.plus(Duration.ofMinutes(20));
		var reminder = task(item, "REMIND", 1);
		assertThat(reminder.availableAt()).isEqualTo(deadline.minus(Duration.ofMinutes(5)));
		clock.setInstant(reminder.availableAt().minusSeconds(1));
		lifecycle.handle(reminder.id(), reminder.payload());
		assertThat(cycles(item)).isEmpty();
		clock.setInstant(reminder.availableAt());
		awaitTask(item, "REMIND", 1);
		lifecycle.handle(reminder.id(), reminder.payload());
		assertThat(cycles(item)).containsExactly(1L);
		problem(send("POST", path + "/renew", null, player()), 403, "ACTION_FORBIDDEN");
		var renewed = read(send("POST", path + "/renew", null, owner), 200);
		var nextDeadline = deadline.plus(Duration.ofMinutes(20));
		assertThat(expires(renewed)).isEqualTo(nextDeadline);
		assertThat(renewed.path("revision").asLong()).isEqualTo(2L);
		clock.setInstant(deadline);
		awaitTask(item, "EXPIRE", 1);
		assertThat(get(path, owner).path("status").asText()).isEqualTo("ACTIVE");
		clock.setInstant(nextDeadline.minus(Duration.ofMinutes(5)));
		awaitTask(item, "REMIND", 2);
		assertThat(cycles(item)).containsExactly(1L, 2L);
		assertThat(jdbc.queryForList("""
				select actionable_until from buddyup.activity_notice
				where availability_id = ? and kind = 'AVAILABILITY_EXPIRING' order by lifecycle_cycle
				""", OffsetDateTime.class, UUID.fromString(id(item))).stream().map(OffsetDateTime::toInstant))
				.containsExactly(deadline, nextDeadline);
		clock.setInstant(nextDeadline);
		awaitTask(item, "EXPIRE", 2);
		assertThat(storedState("spot_availability", item)).isEqualTo("EXPIRED");
		problem(send("POST", path + "/renew", null, owner), 409, "STATE_CONFLICT");
	}

	@Test
	@DisplayName("[renewPublication] Should Extend Pending Applications And Preserve Invite Deadlines - When A Recurring Publication Renews")
	void shouldExtendPendingApplicationsAndPreserveInviteDeadlinesWhenARecurringPublicationRenews() throws Exception {
		var publication = publication(owner, game, "RECURRING_RECRUITMENT");
		var guest = player();
		var application = application(guest, publication);
		var item = availability(guest, game, "RECURRING_PLAYER");
		var invitation = invite(owner, game, item, publication, "RECURRING");
		var oldDeadline = START.plus(WEEK);
		var reminderTime = oldDeadline.minus(Duration.ofHours(24));
		assertThat(task(publication, "REMIND", 1).availableAt()).isEqualTo(reminderTime);
		assertThat(task(item, "REMIND", 1).availableAt()).isEqualTo(reminderTime);
		var renewedAvailability = read(send("POST", AVAILABILITIES + "/" + id(item) + "/renew", null, guest), 200);
		clock.setInstant(reminderTime);
		awaitTask(publication, "REMIND", 1);
		awaitTask(item, "REMIND", 1);
		assertThat(cycles(item)).isEmpty();
		var renewed = read(send("POST", publicationPath(publication) + "/renew", null, owner), 200);
		var deadline = oldDeadline.plus(WEEK);
		assertThat(expires(renewed)).isEqualTo(deadline);
		assertThat(expires(renewedAvailability)).isEqualTo(deadline);
		assertThat(expires(get(interaction(application), guest))).isEqualTo(deadline);
		assertThat(expires(get(interaction(invitation), guest))).isEqualTo(expires(invitation));
		clock.setInstant(oldDeadline);
		awaitTask(publication, "EXPIRE", 1);
		awaitTask(item, "EXPIRE", 1);
		assertThat(storedState("recruitment_publication", publication)).isEqualTo("OPEN");
		assertThat(storedState("recruitment_availability", item)).isEqualTo("ACTIVE");
		assertThat(get(interaction(application), guest).path("status").asText()).isEqualTo("PENDING");
		clock.setInstant(deadline.minus(Duration.ofHours(24)));
		awaitTask(publication, "REMIND", 2);
		awaitTask(item, "REMIND", 2);
		assertThat(cycles(item)).containsExactly(2L);
		assertThat(jdbc.queryForList("""
				select lifecycle_cycle from buddyup.activity_notice where publication_id = ?
				and kind = 'PUBLICATION_EXPIRING' order by lifecycle_cycle
				""", Long.class, UUID.fromString(id(publication)))).containsExactly(1L, 2L);
		clock.setInstant(deadline);
		awaitTask(publication, "EXPIRE", 2);
		assertThat(storedState("recruitment_publication", publication)).isEqualTo("EXPIRED");
		assertThat(storedState("recruitment_application", application)).isEqualTo("EXPIRED");
	}

	@Test
	@DisplayName("[handle] Should Close Linked Invites And Preserve Direct Invites - When The Spot Publication And Availability Expire")
	void shouldCloseLinkedInvitesAndPreserveDirectInvitesWhenTheSpotPublicationAndAvailabilityExpire() throws Exception {
		var publication = publication(owner, game, "SPOT_GROUP");
		var guest = player();
		var item = availability(guest, game, "SPOT_PLAYER");
		var candidate = application(guest, publication);
		var linked = invite(owner, game, item, publication, "SPOT");
		var direct = invite(owner, game, item, null, "SPOT");
		problem(send("POST", publicationPath(publication) + "/renew", null, owner), 409, "STATE_CONFLICT");
		clock.setInstant(START.plus(Duration.ofMinutes(20)).plusSeconds(1));
		awaitTask(publication, "EXPIRE", 1);
		awaitTask(item, "EXPIRE", 1);
		assertThat(storedState("spot_publication", publication)).isEqualTo("EXPIRED");
		assertThat(storedState("spot_availability", item)).isEqualTo("EXPIRED");
		assertThat(storedState("spot_application", candidate)).isEqualTo("EXPIRED");
		var closed = get(interaction(linked), guest);
		assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(closed.path("closeReason").asText()).isEqualTo("PUBLICATION_CLOSED");
		assertThat(Instant.parse(closed.path("closedAt").asText())).isEqualTo(expires(publication));
		assertThat(get(interaction(direct), guest).path("status").asText()).isEqualTo("PENDING");
		read(send("POST", interaction(direct) + "/accept", null, guest), 200);
	}

	@Test
	@DisplayName("[leaveAcceptedInteraction] Should Persist Publication And Request Expiry - When A Participant Leaves Before The Worker Runs")
	void shouldPersistPublicationAndRequestExpiryWhenAParticipantLeavesBeforeTheWorkerRuns() throws Exception {
		var publication = publication(owner, game, "SPOT_GROUP", 2);
		var guest = player();
		var accepted = application(guest, publication);
		read(send("POST", interaction(accepted) + "/accept", null, owner), 200);
		var pending = application(player(), publication);
		var expiration = task(publication, "EXPIRE", 1);
		jdbc.update("update buddyup.persistent_task set available_at = available_at + interval '1 minute' where id = ?",
				expiration.id());
		clock.setInstant(expires(publication));
		var result = read(send("POST", interaction(accepted) + "/leave", null, guest), 200);
		assertThat(result.path("publication").path("status").asText()).isEqualTo("EXPIRED");
		assertThat(storedState("spot_application", pending)).isEqualTo("EXPIRED");
	}

	@Test
	@DisplayName("[removeGame] Should Close Only Affected Resources And Pending Requests - When A Player Removes A Game")
	void shouldCloseOnlyAffectedResourcesAndPendingRequestsWhenAPlayerRemovesAGame() throws Exception {
		var spot = publication(owner, game, "SPOT_GROUP");
		var recurring = publication(owner, game, "RECURRING_RECRUITMENT");
		var spotItem = availability(owner, game, "SPOT_PLAYER");
		var recurringItem = availability(owner, game, "RECURRING_PLAYER");
		var other = player();
		var accepted = application(other, spot);
		read(send("POST", interaction(accepted) + "/accept", null, owner), 200);
		var anotherPublication = publication(other, game, "SPOT_GROUP");
		var inbound = application(other, recurring);
		var outbound = application(owner, anotherPublication);
		var direct = invite(other, game, spotItem, null, "SPOT");
		var anotherGame = game("other");
		var unrelated = availability(owner, anotherGame, "SPOT_PLAYER");
		addGameToProfile(owner, game);
		assertThat(send("DELETE", "/v1/profiles/me/games/" + game.id(), null, owner).statusCode()).isEqualTo(204);
		for (var value : List.of(spot, recurring)) {
			assertClosed(get(publicationPath(value), owner));
		}
		for (var value : List.of(spotItem, recurringItem)) {
			assertClosed(get(AVAILABILITIES + "/" + id(value), owner));
		}
		for (var value : List.of(inbound, outbound, direct)) {
			assertClosed(get(interaction(value), owner));
		}
		assertThat(get(interaction(accepted), owner).path("status").asText()).isEqualTo("ACCEPTED");
		assertThat(get(publicationPath(anotherPublication), owner).path("status").asText()).isEqualTo("OPEN");
		assertThat(get(AVAILABILITIES + "/" + id(unrelated), owner).path("status").asText()).isEqualTo("ACTIVE");
		clock.setInstant(START.plus(Duration.ofMinutes(15)));
		awaitTask(spotItem, "REMIND", 1);
		assertThat(cycles(spotItem)).isEmpty();
	}

	private void assertClosed(JsonNode value) {
		assertThat(value.path("status").asText()).isEqualTo("CLOSED");
		assertThat(value.path("closeReason").asText()).isEqualTo("GAME_REMOVED");
	}

	@Test
	@DisplayName("[deleteAccount] Should Close Encounters And Friendships While Preserving History - When The Account Is Deleted")
	void shouldCloseEncountersAndFriendshipsWhilePreservingHistoryWhenTheAccountIsDeleted() throws Exception {
		var other = player();
		var third = player();
		var spot = publication(owner, game, "SPOT_GROUP");
		var spotItem = availability(owner, game, "SPOT_PLAYER");
		var accepted = application(other, spot);
		read(send("POST", interaction(accepted) + "/accept", null, owner), 200);
		var availableGame = game("recurring");
		var recurring = publication(owner, availableGame, "RECURRING_RECRUITMENT");
		var recurringItem = availability(owner, availableGame, "RECURRING_PLAYER");
		var otherPublication = publication(other, game, "SPOT_GROUP");
		var inbound = application(other, recurring);
		var outbound = application(owner, otherPublication);
		var direct = invite(other, game, spotItem, null, "SPOT");
		var otherItem = availability(other, availableGame, "RECURRING_PLAYER");
		var invitation = invite(owner, availableGame, otherItem, recurring, "RECURRING");
		var friendship = read(send("POST", "/v1/friendships", Map.of("recipientId", other.id()), owner), 201);
		read(send("POST", "/v1/friendships/" + id(friendship) + "/accept", null, other), 200);
		var pending = read(send("POST", "/v1/friendships", Map.of("recipientId", owner.id()), third), 201);
		var unrelated = read(send("POST", "/v1/friendships", Map.of("recipientId", third.id()), other), 201);
		jdbc.update("""
				insert into buddyup.activity_notice (id, recipient_id, kind, interaction_id, publication_revision, created_at)
				values (gen_random_uuid(), ?, 'PARTICIPANT_REMOVED', ?, 1, ?)
				""", owner.id(), UUID.fromString(id(accepted)), OffsetDateTime.now(clock));
		addGameToProfile(owner, game);
		var proof = read(send("POST", "/v1/auth/reauthentications",
				Map.of("purpose", "DELETE_ACCOUNT", "password", PASSWORD), owner), 200);
		var result = send("DELETE", "/v1/accounts/me", null, owner,
				Map.of("X-Reauthentication-Token", proof.path("reauthenticationToken").asText()));
		assertThat(result.statusCode()).as(result.body()).isEqualTo(204);
		assertThat(storedState("spot_publication", spot)).isEqualTo("CLOSED");
		assertThat(storedState("recruitment_publication", recurring)).isEqualTo("CLOSED");
		assertThat(storedState("spot_availability", spotItem)).isEqualTo("CLOSED");
		assertThat(storedState("recruitment_availability", recurringItem)).isEqualTo("CLOSED");
		assertThat(storedState("friendship", friendship)).isEqualTo("REMOVED");
		assertThat(storedState("friendship", pending)).isEqualTo("CANCELLED");
		assertThat(storedState("friendship", unrelated)).isEqualTo("PENDING");
		var expected = Map.of(inbound, "PUBLICATION_CLOSED", outbound, "ACTOR_CANCELLED",
				direct, "AVAILABILITY_CANCELLED", invitation, "PUBLICATION_CLOSED");
		for (var entry : expected.entrySet()) {
			var closed = get(interaction(entry.getKey()), other);
			assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
			assertThat(closed.path("closeReason").asText()).isEqualTo(entry.getValue());
			assertThat(Instant.parse(closed.path("closedAt").asText())).isEqualTo(START);
		}
		var historical = get(interaction(accepted), other);
		assertThat(historical.path("status").asText()).isEqualTo("ACCEPTED");
		assertThat(historical.path("recipientId").asText()).isEqualTo(owner.id().toString());
		assertThat(historical.toString()).doesNotContain("Lifecycle Tester");
		assertThat(send("GET", "/v1/profiles/" + owner.id(), null, other).statusCode()).isEqualTo(404);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.player_game_profile where account_id = ?",
				Integer.class, owner.id())).isZero();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.activity_notice where recipient_id = ?",
				Integer.class, owner.id())).isZero();
		assertThat(get(publicationPath(otherPublication), other).path("status").asText()).isEqualTo("OPEN");
		assertThat(get(AVAILABILITIES + "/" + id(otherItem), other).path("status").asText()).isEqualTo("ACTIVE");
	}

	private List<Long> cycles(JsonNode item) {
		return jdbc.queryForList("""
				select lifecycle_cycle from buddyup.activity_notice where availability_id = ?
				and kind = 'AVAILABILITY_EXPIRING' order by lifecycle_cycle
				""", Long.class, UUID.fromString(id(item)));
	}

	private String storedState(String table, JsonNode item) {
		return jdbc.queryForObject("select status from buddyup." + table + " where id = ?", String.class, UUID.fromString(id(item)));
	}

	private Task task(JsonNode item, String action, long cycle) {
		return jdbc.queryForObject("""
				select id, payload, status, available_at from buddyup.persistent_task
				where task_type = 'matchmaking.lifecycle' and origin_id = ?
				  and payload ->> 'cycle' = ? and payload ->> 'action' = ?
				""", (row, index) -> new Task(row.getObject("id", UUID.class), json.readTree(row.getString("payload")),
						row.getString("status"), row.getObject("available_at", OffsetDateTime.class).toInstant()),
				UUID.fromString(id(item)), Long.toString(cycle), action);
	}

	private void awaitTask(JsonNode item, String action, long cycle) throws InterruptedException {
		long cutoff = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < cutoff) {
			if ("COMPLETED".equals(task(item, action, cycle).status())) return;
			Thread.sleep(45);
		}
		assertThat(task(item, action, cycle).status()).isEqualTo("COMPLETED");
	}

	private Game game(String slug) {
		var raw = UUID.randomUUID();
		var mode = UUID.randomUUID();
		jdbc.update("insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active) values (?,?,?,?,true)",
				source, raw, slug, slug);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,'Casual','casual',5,false,false,true)
				""", source, mode, raw);
		return new Game(raw, publicId("games", raw), publicId("game_modes", mode));
	}

	private UUID publicId(String type, UUID raw) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, type, source, raw);
	}

	private Player player() throws Exception {
		var id = UUID.randomUUID();
		var email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id,email_normalized,email_verified_at,password_hash,state,created_at)
				values (?,?,?,?,'ACTIVE',?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		jdbc.update("""
				insert into buddyup.player_profile (account_id,display_name,nickname,nickname_key,country_or_region_code)
				values (?,'Lifecycle Tester',?,?,'BR')
				""", id, id.toString(), id.toString());
		var login = read(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", email, "password", PASSWORD,
				"rememberMe", true), null), 200);
		return new Player(id, login.path("sessionToken").asText());
	}

	private void addGameToProfile(Player player, Game selected) {
		jdbc.update("""
				insert into buddyup.player_game_profile (id,account_id,source_catalog,game_id,created_at,updated_at)
				values (?,?,?,?,now(),now())
				""", UUID.randomUUID(), player.id(), source, selected.rawId());
	}

	private JsonNode publication(Player player, Game selected, String kind) throws Exception {
		return publication(player, selected, kind, 1);
	}

	private JsonNode publication(Player player, Game selected, String kind, int quantity) throws Exception {
		return read(send("POST", PUBLICATIONS, Map.of("kind", kind, "gameId", selected.id(), "modeId", selected.modeId(),
				"positions", List.of(Map.of("quantity", quantity))), player), 201);
	}

	private JsonNode availability(Player player, Game selected, String kind) throws Exception {
		return read(send("POST", AVAILABILITIES, Map.of("kind", kind, "gameIds", List.of(selected.id())), player), 201)
				.path("items").get(0);
	}

	private JsonNode application(Player actor, JsonNode publication) throws Exception {
		return read(send("POST", publicationPath(publication) + "/applications",
				Map.of("positionIds", List.of(position(publication))), actor), 201);
	}

	private JsonNode invite(Player actor, Game selected, JsonNode item, JsonNode publication, String kind) throws Exception {
		var body = publication == null ? Map.of("kind", kind, "gameId", selected.id(), "availabilityId", id(item))
				: Map.of("kind", kind, "gameId", selected.id(), "availabilityId", id(item),
						"publicationId", id(publication), "positionId", position(publication));
		return read(send("POST", "/v1/invitations", body, actor), 201);
	}

	private static String id(JsonNode item) {
		return item.path("id").asText();
	}

	private static String position(JsonNode publication) {
		return id(publication.path("positions").get(0));
	}

	private static String publicationPath(JsonNode publication) {
		return PUBLICATIONS + "/" + id(publication);
	}

	private static String interaction(JsonNode item) {
		return "/v1/interactions/" + id(item);
	}

	private static Instant expires(JsonNode item) {
		return Instant.parse(item.path("expiresAt").asText());
	}

	private JsonNode get(String path, Player player) throws Exception {
		return read(send("GET", path, null, player), 200);
	}

	private void problem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
	}

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private HttpResponse<String> send(String method, String path, Object body, Player actor) throws Exception {
		return send(method, path, body, actor, Map.of());
	}

	private HttpResponse<String> send(String method, String path, Object body, Player actor, Map<String, String> headers)
			throws Exception {
		var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		headers.forEach(builder::header);
		if (actor != null) builder.header("Authorization", "Bearer " + actor.token());
		if (body != null) builder.header("Content-Type", "application/json");
		var payload = body == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
		return http.send(builder.method(method, payload).build(), HttpResponse.BodyHandlers.ofString());
	}

	private record Player(UUID id, String token) {}
	private record Game(UUID rawId, UUID id, UUID modeId) {}
	private record Task(UUID id, JsonNode payload, String status, Instant availableAt) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock encounterLifecycleClock() {
			return new TestClock(START);
		}
	}
}
