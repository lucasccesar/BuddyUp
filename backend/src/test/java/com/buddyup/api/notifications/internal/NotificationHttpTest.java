package com.buddyup.api.notifications.internal;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-notification-key-0123456789",
		"buddyup.registration.from=notifications@buddyup.test", "buddyup.notifications.push-enabled=true",
		"buddyup.tasks.poll-ms=100", "buddyup.tasks.retry-base-seconds=1"})
class NotificationHttpTest {
	private static final Instant START = Instant.parse("2026-11-30T16:00:00Z");
	private static final String PASSWORD = "test-only-notification-password";
	private static final String NOTICES = "/v1/notifications";
	private static final String INVITE_PREFS = NOTICES + "/preferences/INVITATION_RECEIVED";
	private static final PushStub expo = PushStub.start();

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();
	@Container
	static final GenericContainer<?> mailpit = new GenericContainer<>(DockerImageName.parse("axllent/mailpit:v1.34.0"))
			.withExposedPorts(1025, 8025);

	@DynamicPropertySource
	static void externalServices(DynamicPropertyRegistry properties) {
		properties.add("buddyup.notifications.expo-base-url", expo::baseUrl);
		properties.add("spring.mail.host", mailpit::getHost);
		properties.add("spring.mail.port", () -> mailpit.getMappedPort(1025));
	}

	@AfterAll
	static void stopPushStub() {
		expo.server.stop(0);
	}

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired TestClock clock;
	@Autowired PasswordEncoder passwords;
	@Autowired ObjectMapper json;

	private final HttpClient http = HttpClient.newHttpClient();
	private UUID game;
	private UUID mode;
	private Player sender;
	private Player recipient;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		String source = "notification-test-" + UUID.randomUUID();
		UUID raw = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Notice Game', 'notice-game', true)
				""", source, raw);
		game = jdbc.queryForObject("select md5(jsonb_build_array('games', ?::text, ?::uuid)::text)::uuid",
				UUID.class, source, raw);
		UUID modeId = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, false, false, true)
				""", source, modeId, raw);
		mode = jdbc.queryForObject("select md5(jsonb_build_array('game_modes', ?::text, ?::uuid)::text)::uuid",
				UUID.class, source, modeId);
		sender = player();
		recipient = player();
	}

	@Test
	@DisplayName("[push] Should Keep The Inbox And Cancel Retries - When Push Fails And The Invitation Is Declined")
	void shouldKeepInboxAndCancelRetriesWhenPushFailsAndInvitationIsDeclined() throws Exception {
		String token = register(recipient);
		expo.status.put(token, 503);
		var invite = invite(availability(recipient));
		var notice = notice(recipient);
		UUID noticeId = uuid(notice);
		assertThat(notice.path("interactionId").asText()).isEqualTo(invite.toString());
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			assertThat(attempts(noticeId)).isEqualTo(1);
			assertThat(taskStatus(noticeId, NotificationTasks.PUSH)).isEqualTo("PENDING");
		});
		assertThat(expo.requests(token)).hasSize(1);
		assertThat(read(send("GET", NOTICES, null, sender), 200).path("items").values()).isEmpty();
		String detail = NOTICES + "/inbox/" + noticeId;
		assertThat(read(send("GET", detail, null, recipient), 200)).isEqualTo(notice);
		problem(send("GET", detail, null, sender), 404, "NOTIFICATION_NOT_FOUND");
		String readPath = NOTICES + "/inbox/" + noticeId + "/read";
		problem(send("PUT", readPath, null, sender), 404, "NOTIFICATION_NOT_FOUND");
		assertThat(send("PUT", readPath, null, recipient).statusCode()).isEqualTo(204);
		var firstRead = notice(recipient).path("readAt");
		read(send("POST", "/v1/interactions/" + invite + "/decline", null, recipient), 200);
		clock.setInstant(START.plusSeconds(2));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
				assertThat(deliveryState(noticeId)).isEqualTo("CANCELLED"));
		assertThat(expo.requests(token)).hasSize(1);
		assertThat(send("PUT", readPath, null, recipient).statusCode()).isEqualTo(204);
		assertThat(notice(recipient).path("readAt")).isEqualTo(firstRead);
		assertThat(read(send("GET", "/v1/interactions/" + invite, null, recipient), 200)
				.path("closeReason").asText()).isEqualTo("RECIPIENT_DECLINED");
	}

	@Test
	@DisplayName("[push] Should Retry And Record The Provider Receipt - When Only The Availability Has Expired")
	void shouldRetryAndRecordProviderReceiptWhenOnlyAvailabilityHasExpired() throws Exception {
		String token = register(recipient);
		expo.status.put(token, 429);
		UUID availability = availability(recipient);
		clock.setInstant(START.plus(Duration.ofMinutes(10)));
		UUID invite = invite(availability);
		UUID notice = uuid(notice(recipient));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			assertThat(attempts(notice)).isEqualTo(1);
			assertThat(taskStatus(notice, NotificationTasks.PUSH)).isEqualTo("PENDING");
		});
		expo.status.put(token, 200);
		clock.setInstant(START.plus(Duration.ofMinutes(20)));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
				assertThat(deliveryState(notice)).isEqualTo("TICKETED"));
		assertThat(expo.requests(token)).hasSize(2);
		var request = expo.requests(token).getLast();
		assertThat(request.path("expiration").asLong()).isEqualTo(START.plus(Duration.ofMinutes(40)).getEpochSecond());
		assertThat(request.path("data").propertyNames()).containsExactly("notificationId");
		assertThat(request.path("data").path("notificationId").asText()).isEqualTo(notice.toString());
		assertThat(read(send("GET", "/v1/interactions/" + invite, null, recipient), 200)
				.path("status").asText()).isEqualTo("PENDING");
		clock.setInstant(START.plus(Duration.ofMinutes(40)));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
				assertThat(deliveryState(notice)).isEqualTo("DELIVERED"));
		assertThat(expo.requests(token)).hasSize(2);
	}

	@Test
	@DisplayName("[email] Should Send By SMTP And Keep The Inbox - When Invitation Push Is Disabled By Preference")
	void shouldSendBySmtpAndKeepInboxWhenInvitationPushIsDisabledByPreference() throws Exception {
		String token = register(recipient);
		read(send("PUT", INVITE_PREFS, Map.of("pushEnabled", false, "emailEnabled", true), recipient), 200);
		var preferences = read(send("GET", NOTICES + "/preferences", null, recipient), 200).values();
		assertThat(preferences).anySatisfy(preference -> {
			assertThat(preference.path("kind").asText()).isEqualTo("COMPLIMENT_REMINDER");
			assertThat(preference.path("pushEnabled").asBoolean()).isTrue();
			assertThat(preference.path("emailEnabled").asBoolean()).isFalse();
		});
		invite(availability(recipient));
		UUID notice = uuid(notice(recipient));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
				assertThat(taskStatus(notice, NotificationTasks.EMAIL)).isEqualTo("COMPLETED"));
		var inbox = URI.create("http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025) + "/api/v1/messages");
		var messages = read(http.send(HttpRequest.newBuilder(inbox).GET().build(), HttpResponse.BodyHandlers.ofString()), 200);
		assertThat(messages.path("messages").values()).anySatisfy(message -> {
			assertThat(message.path("To").get(0).path("Address").asText()).isEqualTo(recipient.email());
			assertThat(message.path("Subject").asText()).isEqualTo("BuddyUp");
		});
		assertThat(expo.requests(token)).isEmpty();
		assertThat(taskStatus(notice, NotificationTasks.PUSH)).isNull();
		assertThat(jdbc.queryForObject("select email_sent_at from buddyup.activity_notice where id = ?",
				OffsetDateTime.class, notice)).isNotNull();
	}

	@Test
	@DisplayName("[register] Should Transfer A Device Only After Its Former Session Ends - When Another Account Registers It")
	void shouldTransferDeviceOnlyAfterFormerSessionEndsWhenAnotherAccountRegistersIt() throws Exception {
		String token = register(recipient);
		problem(send("PUT", NOTICES + "/push-devices", Map.of("token", token), sender), 409, "PUSH_DEVICE_UNAVAILABLE");
		problem(send("PUT", NOTICES + "/push-devices", Map.of("token", "not-a-push-token"), sender), 400, "INVALID_REQUEST");
		problem(send("GET", NOTICES, null, null), 401, "SESSION_REQUIRED");
		assertThat(send("DELETE", "/v1/auth/session", null, recipient).statusCode()).isEqualTo(204);
		var moved = read(send("PUT", NOTICES + "/push-devices", Map.of("token", token), sender), 200);
		assertThat(moved.path("token").isMissingNode()).isTrue();
		assertThat(jdbc.queryForObject("select account_id from buddyup.notification_device where id = ?", UUID.class, uuid(moved)))
				.isEqualTo(sender.id());
		assertThat(send("DELETE", NOTICES + "/push-devices/" + uuid(moved), null, sender).statusCode()).isEqualTo(204);
		assertThat(jdbc.queryForObject("select disabled_at from buddyup.notification_device where id = ?",
				OffsetDateTime.class, uuid(moved))).isNotNull();
	}

	@Test
	@DisplayName("[push] Should Stop Retries And Preserve The Notice - When The Linked Recruitment Closes")
	void shouldStopRetriesAndPreserveNoticeWhenLinkedRecruitmentCloses() throws Exception {
		String token = register(recipient);
		expo.status.put(token, 503);
		var posting = read(send("POST", "/v1/publications", Map.of("kind", "RECURRING_RECRUITMENT", "gameId", game,
				"modeId", mode, "positions", List.of(Map.of("quantity", 1))), sender), 201);
		UUID availability = availability(recipient, "RECURRING_PLAYER");
		UUID invite = uuid(read(send("POST", "/v1/invitations", Map.of("kind", "RECURRING", "availabilityId", availability,
				"gameId", game, "publicationId", uuid(posting), "positionId", uuid(posting.path("positions").get(0))),
				sender), 201));
		UUID notice = uuid(notice(recipient));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			assertThat(attempts(notice)).isEqualTo(1);
			assertThat(taskStatus(notice, NotificationTasks.PUSH)).isEqualTo("PENDING");
		});
		read(send("POST", "/v1/publications/" + uuid(posting) + "/close", null, sender), 200);
		clock.setInstant(START.plusSeconds(2));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(deliveryState(notice)).isEqualTo("CANCELLED"));
		assertThat(expo.requests(token)).hasSize(1);
		assertThat(uuid(notice(recipient))).isEqualTo(notice);
		assertThat(read(send("GET", "/v1/interactions/" + invite, null, recipient), 200)
				.path("closeReason").asText()).isEqualTo("PUBLICATION_CLOSED");
	}

	@Test
	@DisplayName("[receipt] Should Deactivate The Registered Device - When Expo Reports It Is Unregistered")
	void shouldDeactivateRegisteredDeviceWhenExpoReportsItIsUnregistered() throws Exception {
		String token = register(recipient);
		expo.unregisteredTokens.add(token);
		invite(availability(recipient));
		UUID notice = uuid(notice(recipient));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(deliveryState(notice)).isEqualTo("TICKETED"));
		clock.setInstant(START.plus(Duration.ofMinutes(15)));
		await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
			assertThat(deliveryState(notice)).isEqualTo("FAILED");
			assertThat(jdbc.queryForObject("select disabled_at from buddyup.notification_device where push_token = ?",
					OffsetDateTime.class, token)).isNotNull();
		});
		assertThat(expo.requests(token)).hasSize(1);
	}

	private UUID availability(Player account) throws Exception {
		return availability(account, "SPOT_PLAYER");
	}

	private UUID availability(Player account, String kind) throws Exception {
		var result = read(send("POST", "/v1/availabilities",
				Map.of("kind", kind, "gameIds", List.of(game)), account), 201);
		return uuid(result.path("items").get(0));
	}

	private UUID invite(UUID availability) throws Exception {
		return uuid(read(send("POST", "/v1/invitations", Map.of("kind", "SPOT", "availabilityId", availability,
				"gameId", game), sender), 201));
	}

	private String register(Player account) throws Exception {
		String token = "ExpoPushToken[" + UUID.randomUUID() + "]";
		read(send("PUT", NOTICES + "/push-devices", Map.of("token", token), account), 200);
		return token;
	}

	private JsonNode notice(Player account) throws Exception {
		return read(send("GET", NOTICES, null, account), 200).path("items").get(0);
	}

	private int attempts(UUID notice) {
		return jdbc.queryForObject("select attempt_count from buddyup.persistent_task where origin_id = ? and task_type = ?",
				Integer.class, notice, NotificationTasks.PUSH);
	}

	private String taskStatus(UUID notice, String kind) {
		return jdbc.queryForList("select status from buddyup.persistent_task where origin_id = ? and task_type = ?",
				String.class, notice, kind).stream().findFirst().orElse(null);
	}

	private String deliveryState(UUID notice) {
		return jdbc.queryForObject("select state from buddyup.notification_push_delivery where notice_id = ?", String.class, notice);
	}

	private Player player() throws Exception {
		UUID id = UUID.randomUUID();
		String email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		var session = read(send("POST", "/v1/auth/login",
				Map.of("client", "MOBILE", "email", email, "password", PASSWORD, "rememberMe", true), null), 200);
		return new Player(id, email, session.path("sessionToken").asText());
	}

	private UUID uuid(JsonNode node) { return UUID.fromString(node.path("id").asText()); }

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private void problem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
	}

	private HttpResponse<String> send(String method, String path, Object body, Player account) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		if (account != null) request.header("Authorization", "Bearer " + account.token());
		if (body == null) request.method(method, HttpRequest.BodyPublishers.noBody());
		else request.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private record Player(UUID id, String email, String token) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock notificationClock() { return new TestClock(START); }
	}

	private static class PushStub {
		private final HttpServer server;
		private final ObjectMapper json = JsonMapper.builder().build();
		private final Map<String, Integer> status = new ConcurrentHashMap<>();
		private final Map<String, List<JsonNode>> sends = new ConcurrentHashMap<>();
		private final Set<String> unregisteredTokens = ConcurrentHashMap.newKeySet();
		private final Set<String> unregisteredTickets = ConcurrentHashMap.newKeySet();

		private PushStub(HttpServer server) {
			this.server = server;
			server.createContext("/send", this::send);
			server.createContext("/getReceipts", this::receipt);
			server.start();
		}

		static PushStub start() {
			try {
				return new PushStub(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0));
			} catch (IOException failure) {
				throw new IllegalStateException(failure);
			}
		}

		String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/"; }

		List<JsonNode> requests(String token) { return sends.getOrDefault(token, List.of()); }

		private void send(HttpExchange exchange) throws IOException {
			var request = json.readTree(exchange.getRequestBody());
			String token = request.path("to").asText();
			sends.computeIfAbsent(token, ignored -> new CopyOnWriteArrayList<>()).add(request);
			int code = status.getOrDefault(token, 200);
			String ticket = UUID.randomUUID().toString();
			if (code == 200 && unregisteredTokens.contains(token)) unregisteredTickets.add(ticket);
			var body = code == 200 ? Map.of("data", Map.of("status", "ok", "id", ticket)) : Map.of();
			respond(exchange, code, body);
		}

		private void receipt(HttpExchange exchange) throws IOException {
			var request = json.readTree(exchange.getRequestBody());
			String ticket = request.path("ids").get(0).asText();
			var result = unregisteredTickets.contains(ticket)
					? Map.of("status", "error", "details", Map.of("error", "DeviceNotRegistered"))
					: Map.of("status", "ok");
			respond(exchange, 200, Map.of("data", Map.of(ticket, result)));
		}

		private void respond(HttpExchange exchange, int statusCode, Object body) throws IOException {
			try (exchange) {
				byte[] bytes = json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(statusCode, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		}
	}
}
