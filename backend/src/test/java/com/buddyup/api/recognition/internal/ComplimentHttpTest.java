package com.buddyup.api.recognition.internal;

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
class ComplimentHttpTest {
	private static final String PASSWORD = "recognition-test-password";
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String REMINDER = "recognition.compliment-reminder";
	private static final Instant START = Instant.parse("2026-11-30T16:00:00Z");

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired TestClock clock;
	@Autowired ComplimentReminder reminder;

	private final HttpClient http = HttpClient.newHttpClient();
	private String source;
	private UUID game;
	private UUID mode;
	private Player owner;
	private Player guest;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		source = "recognition-test-" + UUID.randomUUID();
		var rawGame = addGame("main");
		var rawMode = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,'Casual','casual',5,false,false,true)
				""", source, rawMode, rawGame);
		jdbc.update("""
				insert into buddyup.compliment_category (source_catalog,game_id,code,is_active)
				values (?,?,'teamwork',true),(?,?,'communication',true),(?,?,'retired',false),(?,?,'other-game',true)
				""", source, rawGame, source, rawGame, source, rawGame, source, addGame("other"));
		game = publicId("games", rawGame);
		mode = publicId("game_modes", rawMode);
		owner = player();
		guest = player();
	}

	@Test
	@DisplayName("[sendCompliment] Should Save One Submission Per Direction And Aggregate Categories - When Participants Send Compliments")
	void shouldSaveOneSubmissionPerDirectionAndAggregateCategoriesWhenParticipantsSendCompliments() throws Exception {
		var application = application(publication(owner, "SPOT_GROUP"), guest);
		assertThat(options(application, guest).path("canSend").asBoolean()).isFalse();
		problem(sendCompliment(application, guest, "teamwork"), 409, "STATE_CONFLICT");
		accept(application, owner);
		var outsider = player();
		problem(sendCompliment(application, outsider, "teamwork"), 404, "INTERACTION_NOT_FOUND");
		problem(sendCompliment(application, null, "teamwork"), 401, "SESSION_REQUIRED");
		problem(sendCompliment(application, guest, "other-game"), 400, "VALIDATION_FAILED");
		problem(sendCompliment(application, guest, "retired"), 400, "VALIDATION_FAILED");
		problem(sendCompliment(application, guest, "teamwork", "teamwork"), 400, "VALIDATION_FAILED");
		assertThat(get(profilePath(owner), outsider).path("items").size()).isZero();
		assertThat(options(application, guest).path("categoryCodes").values().stream().map(JsonNode::asText))
				.containsExactly("communication", "teamwork");

		var command = request("POST", complimentPath(application),
				Map.of("categoryCodes", List.of("communication", "teamwork")), guest);
		var first = http.sendAsync(command, HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(command, HttpResponse.BodyHandlers.ofString());
		var responses = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
		assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(204, 409);
		problem(responses.stream().filter(response -> response.statusCode() == 409).findFirst().orElseThrow(),
				409, "COMPLIMENT_ALREADY_SENT");
		assertThat(options(application, guest).path("sent").asBoolean()).isTrue();
		assertThat(options(application, owner).path("canSend").asBoolean()).isTrue();
		assertThat(sendCompliment(application, owner, "teamwork").statusCode()).isEqualTo(204);
		assertThat(get(profilePath(owner), outsider)).isEqualTo(json.valueToTree(Map.of("items", List.of(
				Map.of("gameId", game.toString(), "categoryCode", "communication", "count", 1),
				Map.of("gameId", game.toString(), "categoryCode", "teamwork", "count", 1)))));
		assertThat(get(profilePath(guest), guest)).isEqualTo(json.valueToTree(Map.of("items", List.of(
				Map.of("gameId", game.toString(), "categoryCode", "teamwork", "count", 1)))));
		assertThat(jdbc.queryForObject("select count(*) from buddyup.compliment where interaction_id = ?",
				Long.class, id(application))).isEqualTo(2L);
	}

	@Test
	@DisplayName("[sendCompliment] Should Expire At Seven Days - When The Other Direction Has Not Sent A Compliment")
	void shouldExpireAtSevenDaysWhenTheOtherDirectionHasNotSentACompliment() throws Exception {
		var invitation = invitation(owner, guest, null);
		accept(invitation, guest);
		var cutoff = START.plus(Duration.ofDays(7));
		clock.setInstant(cutoff.minusSeconds(1));
		var before = options(invitation, owner);
		assertThat(Instant.parse(before.path("expiresAt").asText())).isEqualTo(cutoff);
		assertThat(before.path("canSend").asBoolean()).isTrue();
		assertThat(sendCompliment(invitation, owner, "teamwork").statusCode()).isEqualTo(204);
		clock.setInstant(cutoff);
		problem(sendCompliment(invitation, guest, "teamwork"), 409, "INTERACTION_EXPIRED");
		assertThat(options(invitation, guest).path("canSend").asBoolean()).isFalse();
		assertThat(get(profilePath(owner), guest).path("items").size()).isZero();
	}

	@Test
	@DisplayName("[getComplimentOptions] Should Enable Recognition And Queue Reminders - When Recurring Interactions Are Accepted")
	void shouldEnableRecognitionAndQueueRemindersWhenRecurringInteractionsAreAccepted() throws Exception {
		var application = application(publication(owner, "RECURRING_RECRUITMENT"), guest);
		accept(application, owner);
		var inviter = player();
		var invitation = invitation(inviter, guest, publication(inviter, "RECURRING_RECRUITMENT"));
		accept(invitation, guest);
		assertThat(options(application, owner).path("canSend").asBoolean()).isTrue();
		assertThat(options(invitation, guest).path("canSend").asBoolean()).isTrue();
		assertThat(task(application).availableAt().toInstant()).isEqualTo(START.plus(Duration.ofHours(24)));
		assertThat(task(invitation).availableAt().toInstant()).isEqualTo(START.plus(Duration.ofHours(24)));
	}

	@Test
	@DisplayName("[handle] Should Remind Only The Unsent Direction Once - When Twenty Four Hours Have Elapsed")
	void shouldRemindOnlyTheUnsentDirectionOnceWhenTwentyFourHoursHaveElapsed() throws Exception {
		var invitation = invitation(owner, guest, null);
		accept(invitation, guest);
		assertThat(sendCompliment(invitation, owner, "teamwork").statusCode()).isEqualTo(204);
		var due = START.plus(Duration.ofHours(24));
		var task = task(invitation);
		var payload = json.createObjectNode().put("interactionId", id(invitation).toString());
		assertThat(task.availableAt().toInstant()).isEqualTo(due);
		assertThat(task.expiresAt().toInstant()).isEqualTo(START.plus(Duration.ofDays(7)));
		clock.setInstant(due.minusSeconds(1));
		reminder.handle(task.id(), payload);
		assertThat(reminders(invitation)).isEmpty();
		assertThat(task(invitation).status()).isEqualTo("PENDING");
		clock.setInstant(due);
		awaitCompleted(invitation);
		assertThat(reminders(invitation)).containsExactly(guest.id());
		assertThat(jdbc.queryForObject("""
				select actionable_until from buddyup.activity_notice where interaction_id = ? and kind = 'COMPLIMENT_REMINDER'
				""", OffsetDateTime.class, id(invitation)).toInstant()).isEqualTo(task.expiresAt().toInstant());
		reminder.handle(task.id(), payload);
		assertThat(reminders(invitation)).containsExactly(guest.id());
	}

	@Test
	@DisplayName("[sendCompliment] Should Disable New Compliments And Reminders - When The Accepted Player Leaves")
	void shouldDisableNewComplimentsAndRemindersWhenTheAcceptedPlayerLeaves() throws Exception {
		var invitation = invitation(owner, guest, publication(owner, "SPOT_GROUP"));
		accept(invitation, guest);
		assertThat(sendCompliment(invitation, owner, "teamwork").statusCode()).isEqualTo(204);
		assertThat(options(invitation, guest).path("canSend").asBoolean()).isTrue();
		clock.setInstant(START.plus(Duration.ofMinutes(5)));
		read(send("POST", interactionPath(invitation) + "/leave", null, guest), 200);
		assertThat(options(invitation, guest).path("canSend").asBoolean()).isFalse();
		problem(sendCompliment(invitation, guest, "teamwork"), 409, "STATE_CONFLICT");
		clock.setInstant(START.plus(Duration.ofHours(24)));
		awaitCompleted(invitation);
		assertThat(reminders(invitation)).isEmpty();
		assertThat(get(profilePath(guest), owner).path("items").get(0).path("count").asInt()).isEqualTo(1);
	}

	private UUID addGame(String slug) {
		var id = UUID.randomUUID();
		jdbc.update("insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active) values (?,?,?,?,true)",
				source, id, slug, slug);
		return id;
	}

	private UUID publicId(String type, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, type, source, rawId);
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
				values (?,'Recognition Tester',?,?,'BR')
				""", id, id.toString(), id.toString());
		var login = read(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", email, "password", PASSWORD,
				"rememberMe", true), null), 200);
		return new Player(id, login.path("sessionToken").asText());
	}

	private JsonNode publication(Player player, String kind) throws Exception {
		return read(send("POST", PUBLICATIONS, Map.of("kind", kind, "gameId", game, "modeId", mode,
				"positions", List.of(Map.of("quantity", 1))), player), 201);
	}

	private JsonNode application(JsonNode publication, Player player) throws Exception {
		return read(send("POST", PUBLICATIONS + "/" + id(publication) + "/applications",
				Map.of("positionIds", List.of(position(publication))), player), 201);
	}

	private JsonNode invitation(Player inviter, Player invitee, JsonNode publication) throws Exception {
		boolean recurring = publication != null && "RECURRING_RECRUITMENT".equals(publication.path("kind").asText());
		var availability = read(send("POST", "/v1/availabilities",
				Map.of("kind", recurring ? "RECURRING_PLAYER" : "SPOT_PLAYER", "gameIds", List.of(game)), invitee), 201)
				.path("items").get(0);
		var kind = recurring ? "RECURRING" : "SPOT";
		var command = publication == null ? Map.of("kind", kind, "gameId", game, "availabilityId", id(availability))
				: Map.of("kind", kind, "gameId", game, "availabilityId", id(availability), "publicationId", id(publication),
						"positionId", position(publication));
		return read(send("POST", "/v1/invitations", command, inviter), 201);
	}

	private void accept(JsonNode interaction, Player actor) throws Exception {
		read(send("POST", interactionPath(interaction) + "/accept", null, actor), 200);
	}

	private List<UUID> reminders(JsonNode interaction) {
		return jdbc.queryForList("""
				select recipient_id from buddyup.activity_notice where interaction_id = ? and kind = 'COMPLIMENT_REMINDER'
				""", UUID.class, id(interaction));
	}

	private Task task(JsonNode interaction) {
		return jdbc.queryForObject("""
				select id, status, available_at, expires_at from buddyup.persistent_task where task_type = ? and origin_id = ?
				""", (row, index) -> new Task(row.getObject("id", UUID.class), row.getString("status"),
						row.getObject("available_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class)),
				REMINDER, id(interaction));
	}

	private void awaitCompleted(JsonNode interaction) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
		while (System.nanoTime() < deadline) {
			if ("COMPLETED".equals(task(interaction).status())) return;
			Thread.sleep(40);
		}
		assertThat(task(interaction).status()).isEqualTo("COMPLETED");
	}

	private JsonNode options(JsonNode interaction, Player player) throws Exception {
		return get(complimentPath(interaction), player);
	}

	private HttpResponse<String> sendCompliment(JsonNode interaction, Player player, String... categories) throws Exception {
		return send("POST", complimentPath(interaction), Map.of("categoryCodes", List.of(categories)), player);
	}

	private JsonNode get(String path, Player player) throws Exception {
		var response = send("GET", path, null, player);
		assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
		return read(response, 200);
	}

	private static UUID id(JsonNode item) {
		return UUID.fromString(item.path("id").asText());
	}

	private static UUID position(JsonNode publication) {
		return id(publication.path("positions").get(0));
	}

	private static String interactionPath(JsonNode interaction) {
		return "/v1/interactions/" + id(interaction);
	}

	private static String complimentPath(JsonNode interaction) {
		return interactionPath(interaction) + "/compliments";
	}

	private static String profilePath(Player player) {
		return "/v1/profiles/" + player.id() + "/compliments";
	}

	private void problem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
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
		if (body != null) builder.header("Content-Type", "application/json");
		var payload = body == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
		return builder.method(method, payload).build();
	}

	private record Player(UUID id, String token) {}
	private record Task(UUID id, String status, OffsetDateTime availableAt, OffsetDateTime expiresAt) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock recognitionClock() {
			return new TestClock(START);
		}
	}
}
