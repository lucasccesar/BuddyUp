package com.buddyup.api.moderation.internal;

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
import static org.awaitility.Awaitility.await;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-moderation-secret-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test",
		"buddyup.chat.cleanup-ms=2000"})
class ModerationHttpTest {
	private static final Instant START = Instant.parse("2026-11-30T18:00:00Z");
	private static final String PASSWORD = "test-only-moderation-password";
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String REPORTS = "/v1/reports";
	private static final String QUEUE = "/v1/admin/moderation/reports";

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired TestClock clock;
	@Autowired JdbcTemplate jdbc;
	@Autowired PasswordEncoder passwords;
	@Autowired ObjectMapper json;

	private final HttpClient http = HttpClient.newHttpClient();
	private Player author;
	private Player reporter;
	private UUID game;
	private UUID mode;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		jdbc.update("delete from buddyup.moderation_evidence_access");
		jdbc.update("delete from buddyup.moderation_report");
		String source = "moderation-test-" + UUID.randomUUID();
		UUID rawGame = UUID.randomUUID();
		UUID rawMode = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Report Game', 'report-game', true)
				""", source, rawGame);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, false, false, true)
				""", source, rawMode, rawGame);
		game = publicId("games", source, rawGame);
		mode = publicId("game_modes", source, rawMode);
		author = player(null);
		reporter = player(null);
	}

	@Test
	@DisplayName("[report] Should Reject A New Report At The Exact Deadline - When The Conversation Stops Being Visible")
	void shouldRejectNewReportAtExactDeadlineWhenTheConversationStopsBeingVisible() throws Exception {
		var chat = createChat();
		clock.setInstant(START.plusSeconds(3599));
		var report = read(send("POST", REPORTS, messageReport(chat, 1), reporter.mobile()), 201);
		assertThat(report.path("reporterId").isMissingNode()).isTrue();
		assertThat(report.path("snapshot").isMissingNode()).isTrue();
		clock.setInstant(START.plusSeconds(3600));
		problem(send("POST", REPORTS, messageReport(chat, 1), reporter.mobile()), 404, "REPORT_TARGET_NOT_FOUND");
		assertThat(reportsFor(chat.messageId())).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.chat_message_evidence where message_id = ?",
				Integer.class, chat.messageId())).isEqualTo(1);
	}

	@Test
	@DisplayName("[report] Should Never Capture A Different Revision - When A Message Is Edited Concurrently")
	void shouldNeverCaptureDifferentRevisionWhenMessageIsEditedConcurrently() throws Exception {
		var chat = createChat();
		var report = http.sendAsync(request("POST", REPORTS, messageReport(chat, 1), reporter.mobile()),
				HttpResponse.BodyHandlers.ofString());
		var edit = http.sendAsync(request("PATCH", chat.path(), Map.of("text", "Revised"), author.mobile()),
				HttpResponse.BodyHandlers.ofString());
		assertThat(read(edit.get(15, TimeUnit.SECONDS), 200).path("revision").asLong()).isEqualTo(2);
		var outcome = report.get(15, TimeUnit.SECONDS);
		if (outcome.statusCode() == 201) {
			UUID id = uuid(read(outcome, 201));
			assertThat(jdbc.queryForObject("""
					select e.body from buddyup.moderation_report r join buddyup.chat_message_evidence e
					    on (e.interaction_id, e.message_id, e.reporter_id, e.revision)
					       = (r.interaction_id, r.target_id, r.reporter_id, r.source_revision)
					where r.id = ? and r.source_revision = 1
					""", String.class, id)).isEqualTo("Original");
		} else {
			problem(outcome, 409, "REPORT_REVISION_UNAVAILABLE");
			assertThat(reportsFor(chat.messageId())).isZero();
		}
		int count = reportsFor(chat.messageId());
		problem(send("POST", REPORTS, messageReport(chat, 1), reporter.mobile()), 409, "REPORT_REVISION_UNAVAILABLE");
		assertThat(reportsFor(chat.messageId())).isEqualTo(count);
		assertThat(read(send("POST", REPORTS, messageReport(chat, 2), reporter.mobile()), 201).path("id").asText()).isNotBlank();
	}

	@Test
	@DisplayName("[accessEvidence] Should Audit Access And Return Original Evidence - When Live Chat Content Has Been Purged")
	void shouldAuditAccessAndReturnOriginalEvidenceWhenLiveChatContentHasBeenPurged() throws Exception {
		var chat = createChat();
		UUID id = uuid(read(send("POST", REPORTS, messageReport(chat, 1), reporter.mobile()), 201));
		var moderator = player("MODERATION");
		var privileges = web(moderator);
		read(send("PATCH", chat.path(), Map.of("text", "Different text"), author.mobile()), 200);
		assertThat(send("DELETE", chat.path(), null, author.mobile()).statusCode()).isEqualTo(204);
		clock.setInstant(START.plus(Duration.ofDays(7)).plusSeconds(1800));
		await().atMost(Duration.ofSeconds(12)).untilAsserted(() ->
				assertThat(jdbc.queryForObject("select count(*) from buddyup.chat_conversation where interaction_id = ?",
						Integer.class, chat.interactionId())).isZero());
		var evidence = read(send("POST", evidence(id), Map.of("reason", "  Review original message  "), privileges), 200);
		assertThat(evidence.path("targetType").asText()).isEqualTo("CHAT_MESSAGE");
		assertThat(evidence.path("sourceRevision").asLong()).isEqualTo(1);
		assertThat(evidence.path("schemaVersion").asInt()).isEqualTo(1);
		assertThat(evidence.path("snapshot").path("text").asText()).isEqualTo("Original");
		assertThat(evidence.path("snapshot").path("authorId").asText()).isEqualTo(author.id().toString());
		assertThat(evidence.path("reporterId").asText()).isEqualTo(reporter.id().toString());
		assertThat(jdbc.queryForList("""
				select reason from buddyup.moderation_evidence_access
				where report_id = ? and actor_id = ? and occurred_at = ?
				""", String.class, id, moderator.id(), OffsetDateTime.now(clock))).containsExactly("Review original message");
	}

	@Test
	@DisplayName("[accessEvidence] Should Reject Unjustified And Unauthorized Reads - When Requesting A Report")
	void shouldRejectUnjustifiedAndUnauthorizedReadsWhenRequestingAReport() throws Exception {
		UUID id = uuid(read(send("POST", REPORTS, profileReport(author.id()), reporter.mobile()), 201));
		var moderator = player("MODERATION");
		var moderatorWeb = web(moderator);
		var catalog = web(player("CATALOG"));
		var reporterWeb = web(reporter);
		var reason = Map.of("reason", "Review report");
		problem(send("GET", QUEUE, null, Map.of()), 401, "SESSION_REQUIRED");
		problem(send("GET", QUEUE, null, catalog), 403, "ROLE_FORBIDDEN");
		problem(send("POST", evidence(id), reason, reporterWeb), 403, "ROLE_FORBIDDEN");
		problem(send("POST", evidence(id), reason, moderator.mobile()), 403, "ROLE_FORBIDDEN");
		problem(send("POST", evidence(id), reason,
				Map.of("Cookie", moderatorWeb.get("Cookie"), "Origin", ORIGIN)), 403, "CSRF_INVALID");
		problem(send("POST", evidence(id), Map.of("reason", " "), moderatorWeb), 400, "INVALID_REQUEST");
		problem(send("POST", evidence(id), Map.of("reason", 123), moderatorWeb), 400, "INVALID_REQUEST");
		problem(send("POST", evidence(UUID.randomUUID()), reason, moderatorWeb), 404, "REPORT_NOT_FOUND");
		assertThat(accessesFor(id)).isZero();
		var owner = web(player("OWNER"));
		read(send("POST", evidence(id), reason, owner), 200);
		assertThat(accessesFor(id)).isEqualTo(1);
		jdbc.update("delete from buddyup.account_staff_role where account_id = ?", moderator.id());
		problem(send("POST", evidence(id), reason, moderatorWeb), 403, "ROLE_FORBIDDEN");
		assertThat(accessesFor(id)).isEqualTo(1);
	}

	@Test
	@DisplayName("[report] Should Preserve Profile And Publication Snapshots - When Their Source Is Edited")
	void shouldPreserveProfileAndPublicationSnapshotsWhenTheirSourceIsEdited() throws Exception {
		var profileId = uuid(read(send("POST", REPORTS, profileReport(author.id()), reporter.mobile()), 201));
		var publication = createPublication("SPOT_GROUP");
		var target = uuid(publication);
		long revision = publication.path("revision").asLong();
		var publicationId = uuid(read(send("POST", REPORTS, publicationReport(target, revision), reporter.mobile()), 201));
		jdbc.update("update buddyup.player_profile set bio = 'Edited profile' where account_id = ?", author.id());
		read(send("PATCH", "/v1/publications/" + target, Map.of("revision", revision,
				"positions", List.of(Map.of("quantity", 2))), author.mobile()), 200);
		problem(send("POST", REPORTS, publicationReport(target, revision), reporter.mobile()), 409,
				"REPORT_REVISION_UNAVAILABLE");
		var staff = web(player("MODERATION"));
		var profile = read(send("POST", evidence(profileId), Map.of("reason", "Review profile"), staff), 200);
		assertThat(profile.path("snapshot").path("bio").asText()).isEqualTo("Original bio");
		assertThat(profile.path("snapshot").path("email").isMissingNode()).isTrue();
		assertThat(profile.path("sourceRevision").isNull()).isTrue();
		var posting = read(send("POST", evidence(publicationId), Map.of("reason", "Review publication"), staff), 200);
		assertThat(posting.path("snapshot").path("positions").get(0).path("quantity").asInt()).isEqualTo(1);
		assertThat(posting.path("sourceRevision").asLong()).isEqualTo(revision);
	}

	@Test
	@DisplayName("[report] Should Reject Hidden Targets And Invalid Data - When The Reporter Cannot See The Target")
	void shouldRejectHiddenTargetsAndInvalidDataWhenTheReporterCannotSeeTarget() throws Exception {
		var publication = createPublication("RECURRING_RECRUITMENT");
		var chat = createChat();
		var stranger = player(null);
		problem(send("POST", REPORTS, messageReport(chat, 1), stranger.mobile()), 404, "REPORT_TARGET_NOT_FOUND");
		problem(send("POST", REPORTS, profileReport(UUID.randomUUID()), reporter.mobile()), 404, "REPORT_TARGET_NOT_FOUND");
		problem(send("POST", REPORTS, profileReport(author.id()), Map.of()), 401, "SESSION_REQUIRED");
		problem(send("POST", REPORTS, Map.of("targetType", "CHAT_MESSAGE", "targetId", chat.messageId(),
				"reason", "Missing interaction and revision"), reporter.mobile()), 400, "INVALID_REQUEST");
		problem(send("POST", REPORTS, Map.of("targetType", "UNKNOWN", "targetId", author.id(),
				"reason", "Unknown type"), reporter.mobile()), 400, "INVALID_REQUEST");
		problem(send("POST", REPORTS, Map.of("targetType", "CHAT_MESSAGE", "targetId", chat.messageId(),
				"interactionId", chat.interactionId(), "revision", 1.5, "reason", "Fractional revision"), reporter.mobile()),
				400, "INVALID_REQUEST");
		jdbc.update("insert into buddyup.account_block (blocker_id, blocked_id, created_at) values (?, ?, ?)",
				author.id(), reporter.id(), OffsetDateTime.now(clock));
		problem(send("POST", REPORTS, publicationReport(uuid(publication), publication.path("revision").asLong()),
				reporter.mobile()), 404, "REPORT_TARGET_NOT_FOUND");
		assertThat(reportsFor(uuid(publication))).isZero();
		assertThat(reportsFor(chat.messageId())).isZero();
	}

	@Test
	@DisplayName("[list] Should Page By Stable Order Without Returning Private Fields - When Cases Share A Timestamp")
	void shouldPageByStableOrderWithoutReturningPrivateFieldsWhenCasesShareTimestamp() throws Exception {
		clock.setInstant(START.plus(Duration.ofMinutes(5)));
		var first = uuid(read(send("POST", REPORTS, profileReport(author.id()), reporter.mobile()), 201));
		var second = uuid(read(send("POST", REPORTS, profileReport(reporter.id()), author.mobile()), 201));
		var staff = web(player("MODERATION"));
		var page = read(send("GET", QUEUE + "?limit=1", null, staff), 200);
		var item = page.path("items").get(0);
		assertThat(item.propertyNames()).containsExactlyInAnyOrder("id", "targetType", "createdAt");
		var next = read(send("GET", QUEUE + "?limit=1&cursor=" + page.path("nextCursor").asText(), null, staff), 200);
		assertThat(List.of(uuid(item), uuid(next.path("items").get(0)))).containsExactlyInAnyOrder(first, second);
		problem(send("GET", QUEUE + "?cursor=broken", null, staff), 400, "INVALID_REQUEST");
		problem(send("GET", QUEUE + "?limit=101", null, staff), 400, "INVALID_REQUEST");
	}

	private Chat createChat() throws Exception {
		var availability = read(send("POST", "/v1/availabilities",
				Map.of("kind", "SPOT_PLAYER", "gameIds", List.of(game)), reporter.mobile()), 201).path("items").get(0);
		var invitation = read(send("POST", "/v1/invitations",
				Map.of("kind", "SPOT", "gameId", game, "availabilityId", uuid(availability)), author.mobile()), 201);
		var interaction = uuid(invitation);
		var message = uuid(read(send("POST", "/v1/chats/" + interaction + "/messages",
				Map.of("id", UUID.randomUUID(), "text", "Original"), author.mobile()), 201));
		return new Chat(interaction, message);
	}

	private JsonNode createPublication(String kind) throws Exception {
		return read(send("POST", "/v1/publications", Map.of("kind", kind, "gameId", game,
				"modeId", mode, "positions", List.of(Map.of("quantity", 1))), author.mobile()), 201);
	}

	private Map<String, Object> messageReport(Chat chat, long revision) {
		return Map.of("targetType", "CHAT_MESSAGE", "targetId", chat.messageId(), "interactionId", chat.interactionId(),
				"revision", revision, "reason", "Report message");
	}

	private Map<String, Object> publicationReport(UUID publicationId, long revision) {
		return Map.of("targetType", "PUBLICATION", "targetId", publicationId, "revision", revision, "reason", "Report publication");
	}

	private Map<String, Object> profileReport(UUID playerId) {
		return Map.of("targetType", "PROFILE", "targetId", playerId, "reason", "Report profile");
	}

	private int reportsFor(UUID targetId) {
		return jdbc.queryForObject("select count(*) from buddyup.moderation_report where target_id = ?", Integer.class, targetId);
	}

	private int accessesFor(UUID id) {
		return jdbc.queryForObject("select count(*) from buddyup.moderation_evidence_access where report_id = ?", Integer.class, id);
	}

	private Player player(String role) throws Exception {
		UUID id = UUID.randomUUID();
		String email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		jdbc.update("""
				insert into buddyup.player_profile (account_id, display_name, nickname, nickname_key, country_or_region_code, bio)
				values (?, 'Report Tester', ?, ?, 'BR', 'Original bio')
				""", id, id.toString(), id.toString());
		if (role != null) jdbc.update("insert into buddyup.account_staff_role (account_id, role) values (?, ?)", id, role);
		var login = read(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", email,
				"password", PASSWORD, "rememberMe", true), Map.of()), 200);
		return new Player(id, email, Map.of("Authorization", "Bearer " + login.path("sessionToken").asText()));
	}

	private Map<String, String> web(Player player) throws Exception {
		var login = send("POST", "/v1/auth/login", Map.of("client", "WEB", "email", player.email(),
				"password", PASSWORD, "rememberMe", true), Map.of("Origin", ORIGIN));
		String csrf = read(login, 200).path("session").path("csrfToken").asText();
		return Map.of("Origin", ORIGIN, "X-CSRF-Token", csrf,
				"Cookie", login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0]);
	}

	private UUID publicId(String kind, String source, UUID id) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, kind, source, id);
	}

	private UUID uuid(JsonNode value) { return UUID.fromString(value.path("id").asText()); }
	private String evidence(UUID id) { return QUEUE + "/" + id + "/evidence-accesses"; }

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private void problem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(value ->
				assertThat(value).startsWith("application/problem+json"));
	}

	private HttpResponse<String> send(String method, String path, Object body, Map<String, String> headers) throws Exception {
		return http.send(request(method, path, body, headers), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest request(String method, String path, Object body, Map<String, String> headers) {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		headers.forEach(request::header);
		if (body == null) return request.method(method, HttpRequest.BodyPublishers.noBody()).build();
		return request.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
	}

	private record Player(UUID id, String email, Map<String, String> mobile) {}
	private record Chat(UUID interactionId, UUID messageId) {
		String path() { return "/v1/chats/" + interactionId + "/messages/" + messageId; }
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class ModerationClockConfiguration {
		@Bean
		@Primary
		TestClock moderationClock() {
			return new TestClock(START);
		}
	}
}
