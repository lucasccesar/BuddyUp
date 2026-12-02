package com.buddyup.api.chat.internal;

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

import com.buddyup.api.chat.ChatEvidence;
import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-chat-secret-012345678901",
		"buddyup.accounts.web-origin=https://buddyup.example.test",
		"buddyup.chat.cleanup-ms=3600000"})
class ChatHttpTest {
	private static final Instant START = Instant.parse("2026-11-30T16:00:00Z");
	private static final String PASSWORD = "test-only-chat-password";

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired TestClock clock;
	@Autowired JdbcTemplate jdbc;
	@Autowired PasswordEncoder passwords;
	@Autowired ObjectMapper json;
	@Autowired ChatEvidence evidence;
	@Autowired ChatService chatService;

	private final HttpClient http = HttpClient.newHttpClient();
	private Player owner;
	private Player candidate;
	private UUID game;
	private UUID mode;
	private JsonNode recruitment;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		String source = "chat-test-" + UUID.randomUUID();
		UUID rawGame = UUID.randomUUID();
		UUID rawMode = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Chat Game', 'chat-game', true)
				""", source, rawGame);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, false, false, true)
				""", source, rawMode, rawGame);
		game = publicId("games", source, rawGame);
		mode = publicId("game_modes", source, rawMode);
		owner = player();
		candidate = player();
	}

	@Test
	@DisplayName("[send] Should Persist One Visible Message - When The Sender Retries Concurrently")
	void shouldPersistOneVisibleMessageWhenTheSenderRetriesConcurrently() throws Exception {
		UUID interaction = application(false);
		String messages = chat(interaction) + "/messages";
		UUID messageId = UUID.randomUUID();
		var payload = Map.of("id", messageId, "text", "Ready to play?");
		assertThat(read(send("GET", messages, null, candidate), 200).path("items").values()).isEmpty();
		var first = http.sendAsync(request("POST", messages, payload, owner).build(), HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(request("POST", messages, payload, owner).build(), HttpResponse.BodyHandlers.ofString());
		var result = first.get(15, TimeUnit.SECONDS);
		var sent = read(result, 201);
		assertThat(read(second.get(15, TimeUnit.SECONDS), 201)).isEqualTo(sent);
		assertThat(result.headers().firstValue("Location")).contains(messages + "/" + messageId);
		assertThat(sent.path("authorId").asText()).isEqualTo(owner.id().toString());
		assertThat(sent.path("revision").asLong()).isEqualTo(1);
		assertThat(sent.path("editedAt").isNull()).isTrue();
		assertThat(read(send("GET", messages, null, candidate), 200).path("items").values()).containsExactly(sent);
		problem(send("POST", messages, payload, candidate), 409, "MESSAGE_ID_CONFLICT");
		var reply = read(send("POST", messages, text("Sure!"), candidate), 201);
		var page = read(send("GET", messages + "?limit=1", null, candidate), 200);
		assertThat(page.path("items").values()).containsExactly(sent);
		var next = read(send("GET", messages + "?after=" + page.path("nextAfter").asLong(), null, candidate), 200);
		assertThat(next.path("items").values()).containsExactly(reply);
		assertThat(next.path("nextAfter").isNull()).isTrue();
	}

	@Test
	@DisplayName("[markRead] Should Publish Only The Latest Read Position - When The Recipient Confirms From Multiple Devices")
	void shouldPublishOnlyTheLatestReadPositionWhenTheRecipientConfirmsFromMultipleDevices() throws Exception {
		UUID interaction = application(false);
		String messages = chat(interaction) + "/messages";
		String status = chat(interaction) + "/read-status";
		var first = read(send("POST", messages, text("First"), owner), 201);
		var second = read(send("POST", messages, text("Second"), owner), 201);
		read(send("GET", messages, null, candidate), 200);
		assertThat(read(send("GET", status, null, owner), 200).path("peerReadThrough").asLong()).isZero();
		var latest = Map.of("messageId", uuid(second));
		String token = read(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email",
				candidate.id() + "@example.test", "password", PASSWORD), null), 200).path("sessionToken").asText();
		var otherDevice = new Player(candidate.id(), token);
		var duplicate = http.sendAsync(request("PUT", status, latest, otherDevice).build(), HttpResponse.BodyHandlers.ofString());
		assertThat(send("PUT", status, latest, candidate).statusCode()).isEqualTo(204);
		assertThat(duplicate.get(15, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
		assertThat(send("PUT", status, Map.of("messageId", uuid(first)), otherDevice).statusCode()).isEqualTo(204);
		assertThat(read(send("GET", status, null, owner), 200).path("peerReadThrough").asLong())
				.isEqualTo(second.path("position").asLong());
		assertThat(read(send("GET", status, null, candidate), 200).path("peerReadThrough").asLong()).isZero();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.chat_change where interaction_id = ?", Integer.class,
				interaction)).isEqualTo(3);
	}

	@Test
	@DisplayName("[markRead] Should Protect The Read Position - When A Session Or Message Is Invalid")
	void shouldProtectTheReadPositionWhenASessionOrMessageIsInvalid() throws Exception {
		String status = chat(application(false)) + "/read-status";
		var other = read(send("POST", chat(invitation(false)) + "/messages", text("In another conversation"), owner), 201);
		var confirmation = Map.of("messageId", uuid(other));
		var stranger = player();
		problem(send("GET", status, null, null), 401, "SESSION_REQUIRED");
		problem(send("PUT", status, confirmation, null), 401, "SESSION_REQUIRED");
		problem(send("GET", status, null, stranger), 404, "CHAT_NOT_FOUND");
		problem(send("PUT", status, confirmation, stranger), 404, "CHAT_NOT_FOUND");
		problem(send("PUT", status, Map.of(), candidate), 400, "INVALID_REQUEST");
		problem(send("PUT", status, Map.of("messageId", "invalid"), candidate), 400, "INVALID_REQUEST");
		problem(send("PUT", status, Map.of("messageId", uuid(other), "readerId", owner.id()), candidate),
				400, "INVALID_REQUEST");
		problem(send("PUT", status, confirmation, candidate), 404, "MESSAGE_NOT_FOUND");
		assertThat(read(send("GET", status, null, owner), 200).path("peerReadThrough").asLong()).isZero();
	}

	@Test
	@DisplayName("[markRead] Should Allow Confirmations Until Visibility Ends - When The Conversation Stops Accepting Messages")
	void shouldAllowConfirmationsUntilVisibilityEndsWhenTheConversationStopsAcceptingMessages() throws Exception {
		String chat = chat(invitation(false));
		String status = chat + "/read-status";
		var sent = read(send("POST", chat + "/messages", text("Before closing"), owner), 201);
		var confirmation = Map.of("messageId", uuid(sent));
		clock.setInstant(START.plusSeconds(3599));
		assertWindow(chat, START.plusSeconds(1800), false);
		assertThat(send("PUT", status, confirmation, candidate).statusCode()).isEqualTo(204);
		assertThat(read(send("GET", status, null, owner), 200).path("peerReadThrough").asLong())
				.isEqualTo(sent.path("position").asLong());
		clock.setInstant(START.plusSeconds(3600));
		problem(send("GET", status, null, owner), 404, "CHAT_NOT_FOUND");
		problem(send("PUT", status, confirmation, candidate), 404, "CHAT_NOT_FOUND");
	}

	@Test
	@DisplayName("[edit] Should Protect Authorship And Conversation Privacy - When A Participant Edits Or Deletes")
	void shouldProtectAuthorshipAndConversationPrivacyWhenAParticipantEditsOrDeletes() throws Exception {
		UUID interaction = invitation(false);
		String messages = chat(interaction) + "/messages";
		var original = read(send("POST", messages, text("original"), owner), 201);
		String message = messages + "/" + uuid(original);
		var stranger = player();
		problem(send("GET", chat(interaction), null, null), 401, "SESSION_REQUIRED");
		problem(send("GET", messages, null, stranger), 404, "CHAT_NOT_FOUND");
		problem(send("GET", message, null, stranger), 404, "CHAT_NOT_FOUND");
		problem(send("POST", messages, text("outside"), stranger), 404, "CHAT_NOT_FOUND");
		problem(send("GET", messages + "/" + UUID.randomUUID(), null, candidate), 404, "MESSAGE_NOT_FOUND");
		problem(send("PATCH", message, Map.of("text", "unauthorized"), candidate), 403, "ACTION_FORBIDDEN");
		problem(send("DELETE", message, null, candidate), 403, "ACTION_FORBIDDEN");
		assertThat(read(send("GET", message, null, candidate), 200)).isEqualTo(original);
		clock.setInstant(START.plusSeconds(10));
		var edited = read(send("PATCH", message, Map.of("text", "edited"), owner), 200);
		assertThat(edited.path("text").asText()).isEqualTo("edited");
		assertThat(edited.path("revision").asLong()).isEqualTo(2);
		assertThat(Instant.parse(edited.path("editedAt").asText())).isEqualTo(clock.instant());
		clock.setInstant(START.plusSeconds(20));
		assertThat(send("DELETE", message, null, owner).statusCode()).isEqualTo(204);
		assertThat(send("DELETE", message, null, owner).statusCode()).isEqualTo(204);
		var deleted = read(send("GET", message, null, candidate), 200);
		assertThat(deleted.path("text").isNull()).isTrue();
		assertThat(deleted.path("revision").asLong()).isEqualTo(3);
		assertThat(Instant.parse(deleted.path("deletedAt").asText())).isEqualTo(clock.instant());
		problem(send("PATCH", message, Map.of("text", "restore"), owner), 409, "MESSAGE_DELETED");
	}

	@Test
	@DisplayName("[send] Should Reject Invalid Text And Attachments - When The Request Violates The Contract")
	void shouldRejectInvalidTextAndAttachmentsWhenTheRequestViolatesTheContract() throws Exception {
		String messages = chat(application(false)) + "/messages";
		problem(send("GET", messages + "?limit=101", null, owner), 400, "INVALID_REQUEST");
		problem(send("POST", messages, text("   "), owner), 400, "INVALID_REQUEST");
		problem(send("POST", messages, text("a".repeat(2001)), owner), 400, "INVALID_REQUEST");
		problem(send("POST", messages, Map.of("id", UUID.randomUUID(), "text", 123), owner), 400, "INVALID_REQUEST");
		problem(send("POST", messages, text("A" + (char) 0 + "B"), owner), 400, "INVALID_REQUEST");
		problem(send("POST", messages, Map.of("id", UUID.randomUUID(), "text", "caption", "image", "file"), owner),
				400, "INVALID_REQUEST");
		problem(send("POST", messages, Map.of("id", UUID.randomUUID(), "video", "file"), owner), 400, "INVALID_REQUEST");
		var invalidJson = request("POST", messages, null, owner).header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{")).build();
		problem(http.send(invalidJson, HttpResponse.BodyHandlers.ofString()), 400, "INVALID_REQUEST");
		var image = request("POST", messages, null, owner).header("Content-Type", "image/png")
				.POST(HttpRequest.BodyPublishers.ofByteArray(new byte[] {1})).build();
		problem(http.send(image, HttpResponse.BodyHandlers.ofString()), 415, "INVALID_REQUEST");
		assertThat(read(send("GET", messages, null, candidate), 200).path("items").values()).isEmpty();
		String emojiText = Character.toString(0x1F44B).repeat(2000);
		assertThat(read(send("POST", messages, text(emojiText), owner), 201).path("text").asText()).isEqualTo(emojiText);
	}

	@Test
	@DisplayName("[view] Should Apply Interaction Deadlines - When A Spot Application Is Accepted And A Direct Invitation Expires")
	void shouldApplyInteractionDeadlinesWhenASpotApplicationIsAcceptedAndADirectInvitationExpires() throws Exception {
		UUID application = application(false);
		UUID invitation = invitation(false);
		clock.setInstant(START.plusSeconds(600));
		read(send("POST", interaction(application) + "/accept", null, owner), 200);
		clock.setInstant(START.plusSeconds(1799));
		String applicationChat = chat(application);
		String invitationChat = chat(invitation);
		read(send("POST", invitationChat + "/messages", text("Still available"), candidate), 201);
		clock.setInstant(START.plusSeconds(1800));
		assertWindow(invitationChat, clock.instant(), false);
		problem(send("POST", invitationChat + "/messages", text("late"), candidate), 409, "CHAT_READ_ONLY");
		assertWindow(applicationChat, START.plusSeconds(2400), true);
		clock.setInstant(START.plusSeconds(2400));
		assertWindow(applicationChat, clock.instant(), false);
		clock.setInstant(START.plusSeconds(3600));
		problem(send("GET", invitationChat + "/messages", null, candidate), 404, "CHAT_NOT_FOUND");
		assertWindow(applicationChat, START.plusSeconds(2400), false);
		clock.setInstant(START.plusSeconds(4200));
		problem(send("GET", applicationChat, null, candidate), 404, "CHAT_NOT_FOUND");
	}

	@Test
	@DisplayName("[view] Should Start The Read-Only Window At Departure - When An Accepted Player Leaves After The Spot Deadline")
	void shouldStartReadOnlyWindowAtDepartureWhenAnAcceptedPlayerLeavesAfterTheSpotDeadline() throws Exception {
		UUID application = application(false);
		clock.setInstant(START.plusSeconds(600));
		read(send("POST", interaction(application) + "/accept", null, owner), 200);
		clock.setInstant(START.plusSeconds(1500));
		read(send("POST", interaction(application) + "/leave", null, candidate), 200);
		assertWindow(chat(application), clock.instant(), false);
		clock.setInstant(START.plusSeconds(3299));
		assertWindow(chat(application), START.plusSeconds(1500), false);
		clock.setInstant(START.plusSeconds(3300));
		problem(send("GET", chat(application), null, candidate), 404, "CHAT_NOT_FOUND");
	}

	@Test
	@DisplayName("[view] Should Keep Recurring Chats Writable For Thirty Minutes - When Teams Respond And Candidates Accept")
	void shouldKeepRecurringChatsWritableForThirtyMinutesWhenTeamsRespondAndCandidatesAccept() throws Exception {
		UUID application = application(true);
		UUID invitation = invitation(true);
		clock.setInstant(START.plusSeconds(600));
		read(send("POST", interaction(application) + "/decline", null, owner), 200);
		read(send("POST", interaction(invitation) + "/accept", null, candidate), 200);
		Instant deadline = START.plusSeconds(2400);
		assertWindow(chat(application), deadline, true);
		assertWindow(chat(invitation), deadline, true);
		clock.setInstant(deadline);
		assertWindow(chat(application), deadline, false);
		assertWindow(chat(invitation), deadline, false);
	}

	@Test
	@DisplayName("[list] Should Preserve Read-Only Access For The Remaining Participant - When The Other Account Is Deleted")
	void shouldPreserveReadOnlyAccessForTheRemainingParticipantWhenTheOtherAccountIsDeleted() throws Exception {
		UUID application = application(false);
		read(send("POST", interaction(application) + "/accept", null, owner), 200);
		String messages = chat(application) + "/messages";
		var sent = read(send("POST", messages, text("Before account deletion"), candidate), 201);
		clock.setInstant(START.plusSeconds(300));
		String proof = read(send("POST", "/v1/auth/reauthentications",
				Map.of("password", PASSWORD, "purpose", "DELETE_ACCOUNT"), candidate), 200).path("reauthenticationToken").asText();
		var deletion = request("DELETE", "/v1/accounts/me", null, candidate).header("X-Reauthentication-Token", proof).build();
		assertThat(http.send(deletion, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);
		assertThat(jdbc.queryForObject("select status from buddyup.spot_application where id = ?", String.class, application))
				.isEqualTo("ACCEPTED");
		String message = messages + "/" + uuid(sent);
		assertThat(read(send("GET", message, null, owner), 200)).isEqualTo(sent);
		problem(send("GET", messages, null, candidate), 401, "SESSION_REVOKED");
		problem(send("POST", messages, text("No longer open"), owner), 409, "CHAT_READ_ONLY");
		problem(send("PATCH", message, Map.of("text", "closed"), owner), 409, "CHAT_READ_ONLY");
		problem(send("DELETE", message, null, owner), 409, "CHAT_READ_ONLY");
		problem(send("PUT", chat(application) + "/read-status", Map.of("messageId", uuid(sent)), owner),
				409, "CHAT_READ_ONLY");
		clock.setInstant(START.plusSeconds(2099));
		assertThat(read(send("GET", messages, null, owner), 200).path("items").values()).containsExactly(sent);
		clock.setInstant(START.plusSeconds(2100));
		problem(send("GET", messages, null, owner), 404, "CHAT_NOT_FOUND");
	}

	@Test
	@DisplayName("[send] Should Reject Messages In Both Directions - When One Participant Blocks The Other")
	void shouldRejectMessagesInBothDirectionsWhenOneParticipantBlocksTheOther() throws Exception {
		UUID invite = invitation(false);
		String messages = chat(invite) + "/messages";
		var sent = read(send("POST", messages, text("Before the block"), candidate), 201);
		clock.setInstant(START.plusSeconds(30));
		jdbc.update("insert into buddyup.account_block (blocker_id, blocked_id, created_at) values (?, ?, ?)",
				owner.id(), candidate.id(), OffsetDateTime.now(clock));
		problem(send("POST", messages, text("Blocked"), candidate), 409, "CHAT_READ_ONLY");
		problem(send("POST", messages, text("Blocked"), owner), 409, "CHAT_READ_ONLY");
		assertThat(read(send("GET", messages, null, owner), 200).path("items").values()).containsExactly(sent);
		String status = chat(invite) + "/read-status";
		problem(send("PUT", status, Map.of("messageId", uuid(sent)), owner), 409, "CHAT_READ_ONLY");
		assertThat(read(send("GET", status, null, candidate), 200).path("peerReadThrough").asLong()).isZero();
		clock.setInstant(START.plusSeconds(1830));
		problem(send("GET", messages, null, owner), 404, "CHAT_NOT_FOUND");
	}

	@Test
	@DisplayName("[purgeExpired] Should Remove Ordinary Messages And Keep Captured Evidence - When Seven Days Elapse")
	void shouldRemoveOrdinaryMessagesAndKeepCapturedEvidenceWhenSevenDaysElapse() throws Exception {
		UUID invite = invitation(false);
		String messages = chat(invite) + "/messages";
		var original = read(send("POST", messages, text("Reported text"), owner), 201);
		var message = uuid(original);
		assertThat(send("PUT", chat(invite) + "/read-status", Map.of("messageId", message), candidate).statusCode()).isEqualTo(204);
		assertThatThrownBy(() -> evidence.preserve(UUID.randomUUID(), invite, message, 1))
				.isInstanceOf(ChatEvidence.MessageUnavailable.class);
		var snapshot = evidence.preserve(candidate.id(), invite, message, 1);
		assertThat(evidence.preserve(candidate.id(), invite, message, 1)).isEqualTo(snapshot);
		read(send("PATCH", messages + "/" + message, Map.of("text", "Updated later"), owner), 200);
		assertThatThrownBy(() -> evidence.preserve(candidate.id(), invite, message, 1))
				.isInstanceOf(ChatEvidence.MessageUnavailable.class);
		assertThat(send("DELETE", messages + "/" + message, null, owner).statusCode()).isEqualTo(204);
		read(send("POST", messages, text("Unreported"), owner), 201);
		clock.setInstant(START.plus(Duration.ofDays(7)).plusSeconds(1799));
		chatService.purgeExpired();
		assertThat(messageCount(invite)).isEqualTo(2);
		clock.setInstant(START.plus(Duration.ofDays(7)).plusSeconds(1800));
		chatService.purgeExpired();
		assertThat(messageCount(invite)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.chat_read_position where interaction_id = ?",
				Integer.class, invite)).isZero();
		assertThat(jdbc.queryForObject("""
				select body from buddyup.chat_message_evidence where id = ? and revision = 1
				""", String.class, snapshot)).isEqualTo("Reported text");
	}

	private int messageCount(UUID interaction) {
		return jdbc.queryForObject("select count(*) from buddyup.chat_message where interaction_id = ?", Integer.class, interaction);
	}

	private void assertWindow(String chat, Instant closes, boolean writable) throws Exception {
		var view = read(send("GET", chat, null, candidate), 200);
		assertThat(Instant.parse(view.path("closesAt").asText())).isEqualTo(closes);
		assertThat(Instant.parse(view.path("visibleUntil").asText())).isEqualTo(closes.plusSeconds(1800));
		assertThat(view.path("writable").asBoolean()).isEqualTo(writable);
	}

	private UUID application(boolean recurring) throws Exception {
		var posting = publication(recurring);
		if (recurring) recruitment = posting;
		return uuid(read(send("POST", "/v1/publications/" + uuid(posting) + "/applications",
				Map.of("positionIds", List.of(uuid(posting.path("positions").get(0)))), candidate), 201));
	}

	private UUID invitation(boolean recurring) throws Exception {
		var availability = read(send("POST", "/v1/availabilities",
				Map.of("kind", recurring ? "RECURRING_PLAYER" : "SPOT_PLAYER", "gameIds", List.of(game)), candidate), 201)
				.path("items").get(0);
		if (!recurring) {
			return uuid(read(send("POST", "/v1/invitations",
					Map.of("kind", "SPOT", "gameId", game, "availabilityId", uuid(availability)), owner), 201));
		}
		var posting = recruitment == null ? publication(true) : recruitment;
		return uuid(read(send("POST", "/v1/invitations", Map.of("kind", "RECURRING", "gameId", game,
				"availabilityId", uuid(availability), "publicationId", uuid(posting),
				"positionId", uuid(posting.path("positions").get(0))), owner), 201));
	}

	private JsonNode publication(boolean recurring) throws Exception {
		return read(send("POST", "/v1/publications",
				Map.of("kind", recurring ? "RECURRING_RECRUITMENT" : "SPOT_GROUP", "gameId", game,
						"modeId", mode, "positions", List.of(Map.of("quantity", 2))), owner), 201);
	}

	private Player player() throws Exception {
		UUID id = UUID.randomUUID();
		String email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		jdbc.update("""
				insert into buddyup.player_profile (account_id, display_name, nickname, nickname_key, country_or_region_code)
				values (?, 'Chat Tester', ?, ?, 'BR')
				""", id, id.toString(), id.toString());
		var login = read(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", email,
				"password", PASSWORD, "rememberMe", true), null), 200);
		return new Player(id, login.path("sessionToken").asText());
	}

	private UUID publicId(String kind, String source, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, kind, source, rawId);
	}

	private Map<String, Object> text(String text) { return Map.of("id", UUID.randomUUID(), "text", text); }
	private UUID uuid(JsonNode node) { return UUID.fromString(node.path("id").asText()); }
	private String chat(UUID interaction) { return "/v1/chats/" + interaction; }
	private String interaction(UUID id) { return "/v1/interactions/" + id; }

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private void problem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(value ->
				assertThat(value).startsWith("application/problem+json"));
	}

	private HttpResponse<String> send(String method, String path, Object body, Player actor) throws Exception {
		return http.send(request(method, path, body, actor).build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest.Builder request(String method, String path, Object body, Player actor) {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		if (actor != null) request.header("Authorization", "Bearer " + actor.token());
		if (body == null) return request.method(method, HttpRequest.BodyPublishers.noBody());
		return request.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
	}

	private record Player(UUID id, String token) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock chatClock() {
			return new TestClock(START);
		}
	}
}
