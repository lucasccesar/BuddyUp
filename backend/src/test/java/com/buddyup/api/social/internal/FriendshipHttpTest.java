package com.buddyup.api.social.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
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
class FriendshipHttpTest {
	private static final String PATH = "/v1/friendships";
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String PASSWORD = "friendship-test-password";
	private static final Instant START = Instant.parse("2026-11-30T15:00:00Z");

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired TestClock clock;

	private final HttpClient http = HttpClient.newHttpClient();
	private UUID requesterId;
	private UUID recipientId;
	private Map<String, String> requester;
	private Map<String, String> recipient;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		requesterId = account();
		recipientId = account();
		requester = mobileSession(requesterId);
		recipient = mobileSession(recipientId);
	}

	@Test
	@DisplayName("[acceptFriendship] Should Create A Bilateral Friendship - When The Recipient Accepts The Pending Request")
	void shouldCreateBilateralFriendshipWhenRecipientAcceptsPendingRequest() throws Exception {
		String path = create(requester, recipientId);
		var pending = read(send("GET", path, null, recipient), 200);
		assertThat(pending.path("requesterId").asText()).isEqualTo(requesterId.toString());
		assertThat(pending.path("recipientId").asText()).isEqualTo(recipientId.toString());
		assertThat(pending.path("status").asText()).isEqualTo("PENDING");
		assertThat(items(requester, "?status=PENDING")).containsExactly(pending);
		assertThat(items(recipient, "?status=PENDING")).containsExactly(pending);
		assertThat(items(requester, "?status=ACCEPTED")).isEmpty();
		assertThat(items(recipient, "?status=ACCEPTED")).isEmpty();
		assertProblem(send("POST", path + "/accept", null, requester), 403, "FRIENDSHIP_FORBIDDEN");
		assertThat(storedStatus(path)).isEqualTo("PENDING");

		clock.setInstant(START.plusSeconds(60));
		var accepted = read(send("POST", path + "/accept", null, recipient), 200);
		assertThat(accepted.path("status").asText()).isEqualTo("ACCEPTED");
		assertThat(Instant.parse(accepted.path("updatedAt").asText())).isEqualTo(clock.instant());
		assertThat(items(requester, "?status=ACCEPTED")).containsExactly(accepted);
		assertThat(items(recipient, "?status=ACCEPTED")).containsExactly(accepted);
		assertThat(items(recipient, "?status=PENDING")).isEmpty();
		assertThat(storedStatus(path)).isEqualTo("ACCEPTED");
		assertProblem(send("POST", path + "/accept", null, recipient), 409, "FRIENDSHIP_STATE_CONFLICT");
		assertProblem(send("POST", PATH, Map.of("recipientId", requesterId), recipient), 409, "FRIENDSHIP_ALREADY_EXISTS");
	}

	@Test
	@DisplayName("[declineFriendship] Should Close The Request And Allow A New One - When The Recipient Declines")
	void shouldCloseRequestAndAllowNewOneWhenRecipientDeclines() throws Exception {
		String path = create(requester, recipientId);
		assertProblem(send("POST", path + "/decline", null, requester), 403, "FRIENDSHIP_FORBIDDEN");
		assertStatus(send("POST", path + "/decline", null, recipient), "DECLINED");
		assertThat(items(requester, "")).isEmpty();
		assertThat(items(recipient, "")).isEmpty();
		assertThat(storedStatus(path)).isEqualTo("DECLINED");
		assertProblem(send("POST", path + "/accept", null, recipient), 409, "FRIENDSHIP_STATE_CONFLICT");
		assertThat(create(recipient, requesterId)).isNotEqualTo(path);
	}

	@Test
	@DisplayName("[cancelFriendship] Should Close The Request - When The Sender Cancels Before Acceptance")
	void shouldCloseRequestWhenSenderCancelsBeforeAcceptance() throws Exception {
		String path = create(requester, recipientId);
		assertProblem(send("POST", path + "/cancel", null, recipient), 403, "FRIENDSHIP_FORBIDDEN");
		assertProblem(send("DELETE", path, null, requester), 409, "FRIENDSHIP_STATE_CONFLICT");
		assertStatus(send("POST", path + "/cancel", null, requester), "CANCELLED");
		assertProblem(send("POST", path + "/accept", null, recipient), 409, "FRIENDSHIP_STATE_CONFLICT");
		assertThat(items(requester, "")).isEmpty();
		assertThat(items(recipient, "")).isEmpty();
		assertThat(storedStatus(path)).isEqualTo("CANCELLED");
	}

	@Test
	@DisplayName("[removeFriendship] Should Remove The Link Silently And Idempotently - When Either Participant Deletes It")
	void shouldRemoveLinkSilentlyAndIdempotentlyWhenEitherParticipantDeletesIt() throws Exception {
		String path = create(requester, recipientId);
		assertStatus(send("POST", path + "/accept", null, recipient), "ACCEPTED");
		long tasksBefore = countTasks();

		var removed = send("DELETE", path, null, recipient);
		assertThat(removed.statusCode()).as(removed.body()).isEqualTo(204);
		assertThat(removed.body()).isEmpty();
		assertThat(send("DELETE", path, null, requester).statusCode()).isEqualTo(204);
		assertThat(items(requester, "")).isEmpty();
		assertThat(items(recipient, "")).isEmpty();
		assertThat(storedStatus(path)).isEqualTo("REMOVED");
		assertThat(countTasks()).isEqualTo(tasksBefore);
		assertThat(create(requester, recipientId)).isNotEqualTo(path);
	}

	@Test
	@DisplayName("[acceptFriendship] Should Leave Chats Unavailable - When The Players Only Share An Accepted Friendship")
	void shouldLeaveChatsUnavailableWhenPlayersOnlyShareAcceptedFriendship() throws Exception {
		String path = create(requester, recipientId);
		assertStatus(send("POST", path + "/accept", null, recipient), "ACCEPTED");
		var chat = send("POST", "/v1/chats", Map.of("friendshipId", id(path), "recipientId", recipientId), requester);
		assertThat(chat.statusCode()).as(chat.body()).isEqualTo(404);
		assertThat(jdbc.queryForObject("""
				select count(*) from buddyup.spot_application where applicant_id in (?, ?)
				""", Long.class, requesterId, recipientId)).isZero();
		assertThat(storedStatus(path)).isEqualTo("ACCEPTED");
	}

	@Test
	@DisplayName("[getFriendship] Should Hide The Relationship - When The Caller Is Not A Participant")
	void shouldHideRelationshipWhenCallerIsNotParticipant() throws Exception {
		String path = create(requester, recipientId);
		var outsider = mobileSession(account());
		assertProblem(send("GET", path, null, outsider), 404, "FRIENDSHIP_NOT_FOUND");
		assertProblem(send("POST", path + "/accept", null, outsider), 404, "FRIENDSHIP_NOT_FOUND");
		assertProblem(send("DELETE", path, null, outsider), 404, "FRIENDSHIP_NOT_FOUND");
		assertThat(items(outsider, "")).isEmpty();
		assertThat(storedStatus(path)).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("[createFriendship] Should Keep Exactly One Pending Request - When Players Submit In Opposite Directions Together")
	void shouldKeepExactlyOnePendingRequestWhenPlayersSubmitInOppositeDirectionsTogether() throws Exception {
		var first = http.sendAsync(request("POST", PATH, Map.of("recipientId", recipientId), requester),
				HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(request("POST", PATH, Map.of("recipientId", requesterId), recipient),
				HttpResponse.BodyHandlers.ofString());
		var firstResult = first.get(20, TimeUnit.SECONDS);
		var secondResult = second.get(20, TimeUnit.SECONDS);
		assertThat(List.of(firstResult.statusCode(), secondResult.statusCode())).containsExactlyInAnyOrder(201, 409);
		var created = firstResult.statusCode() == 201 ? firstResult : secondResult;
		assertProblem(firstResult.statusCode() == 409 ? firstResult : secondResult, 409, "FRIENDSHIP_ALREADY_EXISTS");
		assertThat(items(requester, "?status=PENDING")).containsExactly(read(created, 201));
		assertThat(items(recipient, "?status=ACCEPTED")).isEmpty();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.friendship where requester_id in (?, ?)",
				Long.class, requesterId, recipientId)).isEqualTo(1L);
	}

	@Test
	@DisplayName("[listFriendships] Should Page Without Repeating A Result - When Visible Requests Share A Timestamp")
	void shouldPageWithoutRepeatingResultWhenVisibleRequestsShareTimestamp() throws Exception {
		String firstPath = create(requester, recipientId);
		String secondPath = create(requester, account());
		create(recipient, account());
		var first = read(send("GET", PATH + "?status=PENDING&limit=1", null, requester), 200);
		String nextCursor = first.path("nextCursor").asText();
		assertThat(nextCursor).isNotBlank();
		var second = read(send("GET", PATH + "?status=PENDING&limit=1&cursor=" + nextCursor, null, requester), 200);
		assertThat(second.path("nextCursor").isNull()).isTrue();
		assertThat(first.path("items").size()).isEqualTo(1);
		assertThat(second.path("items").size()).isEqualTo(1);
		assertThat(List.of(first.path("items").get(0).path("id").asText(), second.path("items").get(0).path("id").asText()))
				.containsExactlyInAnyOrder(id(firstPath).toString(), id(secondPath).toString());
	}

	@Test
	@DisplayName("[createFriendship] Should Reject Invalid Requests Without A Write - When Inputs Or Credentials Are Invalid")
	void shouldRejectInvalidRequestsWithoutWriteWhenInputsOrCredentialsAreInvalid() throws Exception {
		assertProblem(send("POST", PATH, Map.of("recipientId", recipientId), Map.of()), 401, "SESSION_REQUIRED");
		assertProblem(send("POST", PATH, Map.of(), requester), 400, "VALIDATION_FAILED");
		assertProblem(send("POST", PATH, Map.of("recipientId", "not-a-uuid"), requester), 400, "VALIDATION_FAILED");
		assertProblem(send("POST", PATH, Map.of("recipientId", requesterId), requester), 400, "VALIDATION_FAILED");
		assertProblem(send("POST", PATH, Map.of("recipientId", UUID.randomUUID()), requester), 404, "PROFILE_NOT_FOUND");
		assertProblem(send("GET", PATH + "/not-a-uuid", null, requester), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", PATH + "?status=REMOVED", null, requester), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", PATH + "?status=UNKNOWN", null, requester), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", PATH + "?cursor=invalid", null, requester), 400, "VALIDATION_FAILED");
		assertProblem(send("GET", PATH + "?limit=101", null, requester), 400, "VALIDATION_FAILED");
		assertThat(items(requester, "")).isEmpty();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.friendship where requester_id = ?", Long.class,
				requesterId)).isZero();
	}

	@Test
	@DisplayName("[createFriendship] Should Require CSRF Proof For A Web Write - When The Browser Uses A Session Cookie")
	void shouldRequireCsrfProofForWebWriteWhenBrowserUsesSessionCookie() throws Exception {
		var login = send("POST", "/v1/auth/login", login(requesterId, "WEB"), Map.of("Origin", ORIGIN));
		String csrf = read(login, 200).path("session").path("csrfToken").asText();
		String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
		var withoutCsrf = Map.of("Cookie", cookie, "Origin", ORIGIN);
		assertProblem(send("POST", PATH, Map.of("recipientId", recipientId), withoutCsrf), 403, "CSRF_INVALID");
		assertThat(items(withoutCsrf, "")).isEmpty();
		var withCsrf = new HashMap<>(withoutCsrf);
		withCsrf.put("X-CSRF-Token", csrf);
		assertStatus(send("GET", create(withCsrf, recipientId), null, withoutCsrf), "PENDING");
	}

	@Test
	@DisplayName("[blockPlayer] Should Require A Valid Target And CSRF Proof - When Blocking Through A Web Session")
	void shouldRequireValidTargetAndCsrfProofWhenBlockingThroughWebSession() throws Exception {
		String path = create(requester, recipientId);
		String block = "/v1/blocks/" + requesterId;
		var login = send("POST", "/v1/auth/login", login(recipientId, "WEB"), Map.of("Origin", ORIGIN));
		String csrf = read(login, 200).path("session").path("csrfToken").asText();
		String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
		var web = Map.of("Cookie", cookie, "Origin", ORIGIN, "X-CSRF-Token", csrf);

		assertProblem(send("PUT", block, null, Map.of()), 401, "SESSION_REQUIRED");
		assertProblem(send("PUT", block, null, Map.of("Cookie", cookie, "Origin", ORIGIN)), 403, "CSRF_INVALID");
		assertProblem(send("PUT", "/v1/blocks/invalid", null, web), 400, "VALIDATION_FAILED");
		assertProblem(send("PUT", "/v1/blocks/" + recipientId, null, web), 400, "VALIDATION_FAILED");
		assertProblem(send("PUT", "/v1/blocks/" + UUID.randomUUID(), null, web), 404, "PROFILE_NOT_FOUND");
		assertThat(storedStatus(path)).isEqualTo("PENDING");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.account_block where blocker_id = ?", Long.class,
				recipientId)).isZero();

		assertThat(send("PUT", block, null, web).statusCode()).isEqualTo(204);
		assertThat(storedStatus(path)).isEqualTo("CANCELLED");
		assertThat(items(requester, "")).isEmpty();
		assertProblem(send("POST", path + "/accept", null, recipient), 409, "FRIENDSHIP_STATE_CONFLICT");
	}

	private UUID account() {
		var id = UUID.randomUUID();
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, id + "@example.test", now, passwords.encode(PASSWORD), now);
		return id;
	}

	private Map<String, String> mobileSession(UUID player) throws Exception {
		String token = read(send("POST", "/v1/auth/login", login(player, "MOBILE"), Map.of()), 200)
				.path("sessionToken").asText();
		return Map.of("Authorization", "Bearer " + token);
	}

	private Map<String, String> login(UUID player, String channel) {
		return Map.of("email", player + "@example.test", "password", PASSWORD, "client", channel);
	}

	private String create(Map<String, String> session, UUID recipient) throws Exception {
		var result = send("POST", PATH, Map.of("recipientId", recipient), session);
		var pending = read(result, 201);
		assertThat(pending.path("status").asText()).isEqualTo("PENDING");
		String location = PATH + "/" + pending.path("id").asText();
		assertThat(result.headers().firstValue("Location")).contains(location);
		assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
		return location;
	}

	private Collection<JsonNode> items(Map<String, String> session, String query) throws Exception {
		return read(send("GET", PATH + query, null, session), 200).path("items").values();
	}

	private void assertStatus(HttpResponse<String> response, String status) {
		assertThat(read(response, 200).path("status").asText()).isEqualTo(status);
	}

	private String storedStatus(String path) {
		return jdbc.queryForObject("select status from buddyup.friendship where id = ?", String.class, id(path));
	}

	private UUID id(String path) {
		return UUID.fromString(path.substring(PATH.length() + 1));
	}

	private long countTasks() {
		return jdbc.queryForObject("select count(*) from buddyup.persistent_task", Long.class);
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

	private HttpResponse<String> send(String method, String path, Object body, Map<String, String> headers) throws Exception {
		return http.send(request(method, path, body, headers), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest request(String method, String path, Object body, Map<String, String> headers) {
		var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		headers.forEach(builder::header);
		if (body == null) return builder.method(method, HttpRequest.BodyPublishers.noBody()).build();
		return builder.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock friendshipClock() {
			return new TestClock(START);
		}
	}
}
