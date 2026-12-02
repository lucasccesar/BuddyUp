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
	private static final String NO_SHOW_CASES = "/v1/no-show-cases";
	private static final String NO_SHOW_QUEUE = "/v1/admin/moderation/no-show-cases";
	private static final String NO_SHOW_NOTICE = "MODERATION_CASE_UPDATED";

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
		jdbc.update("delete from buddyup.moderation_action");
		jdbc.update("delete from buddyup.moderation_evidence_access");
		jdbc.update("delete from buddyup.moderation_report");
		jdbc.update("delete from buddyup.no_show_evidence_access");
		jdbc.update("delete from buddyup.activity_notice where no_show_case_id is not null");
		jdbc.update("delete from buddyup.no_show_case");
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

	@Test
	@DisplayName("[apply] Should Hide The Live Message And Preserve Reported Evidence - When A Moderator Acts On An Edited Message")
	void shouldHideLiveMessageAndPreserveReportedEvidenceWhenModeratorActsOnEditedMessage() throws Exception {
		var chat = createChat();
		UUID report = uuid(read(send("POST", REPORTS, messageReport(chat, 1), reporter.mobile()), 201));
		read(send("PATCH", chat.path(), Map.of("text", "Edited"), author.mobile()), 200);
		var moderator = player("MODERATION");
		var staff = web(moderator);
		var request = action("HIDE_CONTENT");
		var result = read(send("POST", actions(report), request, staff), 200);
		assertThat(result.path("changed").asBoolean()).isTrue();
		assertThat(result.path("subjectId").asText()).isEqualTo(author.id().toString());
		assertThat(result.path("actorId").asText()).isEqualTo(moderator.id().toString());
		assertThat(read(send("POST", actions(report), request, staff), 200)).isEqualTo(result);
		var hidden = read(send("GET", chat.path(), null, reporter.mobile()), 200);
		assertThat(hidden.path("text").isNull()).isTrue();
		assertThat(hidden.path("deletedAt").isNull()).isFalse();
		assertThat(hidden.path("revision").asLong()).isEqualTo(3);
		assertThat(read(send("GET", "/v1/chats/" + chat.interactionId() + "/messages", null, author.mobile()), 200)
				.path("items").get(0)).isEqualTo(hidden);
		problem(send("PATCH", chat.path(), Map.of("text", "Reset hidden text"), author.mobile()), 409, "MESSAGE_DELETED");
		problem(send("POST", REPORTS, messageReport(chat, 3), reporter.mobile()), 404, "REPORT_TARGET_NOT_FOUND");
		var evidence = read(send("POST", evidence(report), Map.of("reason", "Review preserved content"), staff), 200);
		assertThat(evidence.path("snapshot").path("text").asText()).isEqualTo("Original");
		assertThat(jdbc.queryForObject("""
				select moderation_hidden_body from buddyup.chat_message where interaction_id = ? and id = ?
				""",
				String.class, chat.interactionId(), chat.messageId())).isEqualTo("Edited");
		assertThat(jdbc.queryForObject("select last_change from buddyup.chat_conversation where interaction_id = ?",
				Long.class, chat.interactionId())).isEqualTo(3);
		assertThat(actionsFor(report)).isEqualTo(1);
	}

	@Test
	@DisplayName("[apply] Should Hide The Public Profile Without Revoking Its Session - When A Moderator Hides A Profile")
	void shouldHidePublicProfileWithoutRevokingItsSessionWhenModeratorHidesProfile() throws Exception {
		UUID report = uuid(read(send("POST", REPORTS, profileReport(author.id()), reporter.mobile()), 201));
		var staff = web(player("MODERATION"));
		assertThat(read(send("POST", actions(report), action("HIDE_CONTENT"), staff), 200).path("changed").asBoolean()).isTrue();
		problem(send("GET", "/v1/profiles/" + author.id(), null, reporter.mobile()), 404, "PROFILE_NOT_FOUND");
		problem(send("GET", "/v1/profiles/" + author.id() + "/compliments", null, reporter.mobile()), 404,
				"PROFILE_NOT_FOUND");
		problem(send("POST", REPORTS, profileReport(author.id()), reporter.mobile()), 404, "REPORT_TARGET_NOT_FOUND");
		read(send("GET", "/v1/profiles/me", null, author.mobile()), 200);
		var evidence = read(send("POST", evidence(report), Map.of("reason", "Review hidden profile"), staff), 200);
		assertThat(evidence.path("snapshot").path("bio").asText()).isEqualTo("Original bio");
	}

	@Test
	@DisplayName("[apply] Should Withdraw A Publication And Close Its Pending Interactions - When The Report Leads To Removal")
	void shouldWithdrawPublicationAndClosePendingInteractionsWhenReportLeadsToRemoval() throws Exception {
		var publication = createPublication("RECURRING_RECRUITMENT");
		UUID application = createApplication(publication);
		var availability = createAvailability(player(null), "RECURRING_PLAYER");
		UUID invitation = createInvitation(author, availability, "RECURRING", publication);
		UUID posting = uuid(publication);
		UUID report = uuid(read(send("POST", REPORTS, publicationReport(posting, publication.path("revision").asLong()),
				reporter.mobile()), 201));
		var staff = web(player("MODERATION"));
		assertThat(read(send("POST", actions(report), action("REMOVE_PUBLICATION"), staff), 200)
				.path("changed").asBoolean()).isTrue();
		problem(send("GET", "/v1/publications/" + posting, null, reporter.mobile()), 404, "PUBLICATION_NOT_FOUND");
		assertThat(jdbc.queryForObject("""
				select moderation_visibility || ':' || status || ':' || close_reason
				from buddyup.recruitment_publication where id = ?
				""", String.class, posting)).isEqualTo("REMOVED:CLOSED:MODERATION_REMOVED");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.matchmaking_discovery_items where id = ?",
				Integer.class, posting)).isZero();
		assertClosed("recruitment_application", application, "PUBLICATION_CLOSED");
		assertClosed("recruitment_invitation", invitation, "PUBLICATION_CLOSED");
		var activities = read(send("GET", "/v1/matchmaking/activities", null, author.mobile()), 200).path("items");
		var removed = activities.values().stream().filter(item -> posting.equals(uuid(item))).findFirst().orElseThrow();
		assertThat(removed.path("status").asText()).isEqualTo("CLOSED");
		assertThat(removed.path("closeReason").isNull()).isTrue();
		var evidence = read(send("POST", evidence(report), Map.of("reason", "Review removed publication"), staff), 200);
		assertThat(evidence.path("snapshot").path("status").asText()).isEqualTo("OPEN");
	}

	@Test
	@DisplayName("[apply] Should Revoke Every Session And Close Encounters - When A Moderator Suspends The Reported Account")
	void shouldRevokeEverySessionAndCloseEncountersWhenModeratorSuspendsReportedAccount() throws Exception {
		var nativeSession = author.mobile();
		var browserSession = web(author);
		var spot = createPublication("SPOT_GROUP");
		var recurring = createPublication("RECURRING_RECRUITMENT");
		var spotAvailability = createAvailability(author, "SPOT_PLAYER");
		var recurringAvailability = createAvailability(author, "RECURRING_PLAYER");
		UUID pending = createApplication(spot);
		UUID inbound = createInvitation(reporter, spotAvailability, "SPOT", null);
		var chat = createChat();
		read(send("POST", "/v1/interactions/" + chat.interactionId() + "/accept", null, reporter.mobile()), 200);
		UUID report = uuid(read(send("POST", REPORTS, messageReport(chat, 1), reporter.mobile()), 201));
		var moderator = player("MODERATION");
		var staff = web(moderator);
		clock.setInstant(START.plusSeconds(120));
		var result = read(send("POST", actions(report), action("SUSPEND_ACCOUNT"), staff), 200);
		assertThat(result.path("changed").asBoolean()).isTrue();
		assertThat(result.path("subjectId").asText()).isEqualTo(author.id().toString());
		problem(send("GET", "/v1/auth/session", null, nativeSession), 401, "SESSION_REVOKED");
		problem(send("GET", "/v1/auth/session", null, browserSession), 401, "SESSION_REVOKED");
		problem(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", author.email(), "password", PASSWORD),
				Map.of()), 401, "AUTHENTICATION_FAILED");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.account_session where account_id = ? and revoked_at is null",
				Integer.class, author.id())).isZero();
		assertClosed("spot_publication", uuid(spot), "ACCOUNT_SUSPENDED");
		assertClosed("recruitment_publication", uuid(recurring), "ACCOUNT_SUSPENDED");
		assertClosed("spot_availability", uuid(spotAvailability), "ACCOUNT_SUSPENDED");
		assertClosed("recruitment_availability", uuid(recurringAvailability), "ACCOUNT_SUSPENDED");
		assertClosed("spot_application", pending, "PUBLICATION_CLOSED");
		assertClosed("spot_invitation", inbound, "AVAILABILITY_CANCELLED");
		problem(send("GET", "/v1/publications/" + uuid(spot), null, reporter.mobile()), 404, "PUBLICATION_NOT_FOUND");
		assertThat(read(send("GET", chat.path(), null, reporter.mobile()), 200).path("text").asText()).isEqualTo("Original");
		assertThat(read(send("GET", "/v1/chats/" + chat.interactionId(), null, reporter.mobile()), 200)
				.path("writable").asBoolean()).isFalse();
		clock.setInstant(START.plusSeconds(1920));
		problem(send("GET", chat.path(), null, reporter.mobile()), 404, "CHAT_NOT_FOUND");
		assertThat(jdbc.queryForObject("select changed from buddyup.moderation_action where report_id = ? and actor_id = ?",
				Boolean.class, report, moderator.id())).isTrue();
	}

	@Test
	@DisplayName("[apply] Should Apply A Confirmed Age Review Once - When Requests Are Retried And Permissions Are Checked")
	void shouldApplyConfirmedAgeReviewOnceWhenRequestsAreRetriedAndPermissionsAreChecked() throws Exception {
		UUID report = uuid(read(send("POST", REPORTS, profileReport(author.id()), reporter.mobile()), 201));
		var moderator = player("MODERATION");
		var staff = web(moderator);
		var catalog = web(player("CATALOG"));
		problem(send("POST", actions(report), action("SUSPEND_ACCOUNT"), catalog), 403, "ROLE_FORBIDDEN");
		problem(send("POST", actions(report), action("SUSPEND_ACCOUNT"), moderator.mobile()), 403, "ROLE_FORBIDDEN");
		problem(send("POST", actions(report), action("SUSPEND_ACCOUNT"),
				Map.of("Origin", ORIGIN, "Cookie", staff.get("Cookie"))), 403, "CSRF_INVALID");
		problem(send("POST", actions(report), action("REVIEW_AGE"), staff), 400, "INVALID_REQUEST");
		problem(send("POST", actions(report), action("REMOVE_PUBLICATION"), staff), 400, "INVALID_REQUEST");
		problem(send("POST", actions(report), Map.of("id", UUID.randomUUID(), "type", "SUSPEND_ACCOUNT",
				"reason", "Review decision", "subjectId", reporter.id()), staff), 400, "INVALID_REQUEST");
		problem(send("POST", actions(UUID.randomUUID()), action("HIDE_CONTENT"), staff), 404, "REPORT_NOT_FOUND");
		assertThat(actionsFor(report)).isZero();
		var inconclusive = Map.of("id", UUID.randomUUID(), "type", "REVIEW_AGE",
				"ageOutcome", "INCONCLUSIVE", "reason", "Review inconclusive");
		assertThat(read(send("POST", actions(report), inconclusive, staff), 200).path("changed").asBoolean()).isFalse();
		read(send("GET", "/v1/auth/session", null, author.mobile()), 200);
		var id = UUID.randomUUID();
		var underage = Map.of("id", id, "type", "REVIEW_AGE", "ageOutcome", "UNDERAGE", "reason", "Confirmed in review");
		var first = http.sendAsync(request("POST", actions(report), underage, staff), HttpResponse.BodyHandlers.ofString());
		var retry = http.sendAsync(request("POST", actions(report), underage, staff), HttpResponse.BodyHandlers.ofString());
		var decision = read(first.get(15, TimeUnit.SECONDS), 200);
		assertThat(decision.path("changed").asBoolean()).isTrue();
		assertThat(read(retry.get(15, TimeUnit.SECONDS), 200)).isEqualTo(decision);
		problem(send("POST", actions(report), Map.of("id", id, "type", "SUSPEND_ACCOUNT", "reason", "Different command"),
				staff), 409, "MODERATION_ACTION_ID_CONFLICT");
		problem(send("GET", "/v1/auth/session", null, author.mobile()), 401, "SESSION_REVOKED");
		assertThat(actionsFor(report)).isEqualTo(2);
	}

	@Test
	@DisplayName("[apply] Should Protect The Owner And Other Staff - When A Moderator Tries To Suspend Them")
	void shouldProtectOwnerAndOtherStaffWhenModeratorTriesToSuspendThem() throws Exception {
		var owner = player("OWNER");
		var staffAccount = player("CATALOG");
		var moderator = web(player("MODERATION"));
		UUID ownerReport = uuid(read(send("POST", REPORTS, profileReport(owner.id()), reporter.mobile()), 201));
		UUID staffReport = uuid(read(send("POST", REPORTS, profileReport(staffAccount.id()), reporter.mobile()), 201));
		problem(send("POST", actions(ownerReport), action("SUSPEND_ACCOUNT"), moderator), 403, "ROLE_FORBIDDEN");
		problem(send("POST", actions(staffReport), action("SUSPEND_ACCOUNT"), moderator), 403, "ROLE_FORBIDDEN");
		var ownerSession = web(owner);
		problem(send("POST", actions(ownerReport), action("SUSPEND_ACCOUNT"), ownerSession), 403, "ROLE_FORBIDDEN");
		assertThat(read(send("POST", actions(staffReport), action("SUSPEND_ACCOUNT"), ownerSession), 200)
				.path("changed").asBoolean()).isTrue();
		assertThat(actionsFor(ownerReport)).isZero();
	}

	private void assertClosed(String table, UUID id, String reason) {
		assertThat(jdbc.queryForObject("select status || ':' || close_reason from buddyup." + table + " where id = ?",
				String.class, id)).isEqualTo("CLOSED:" + reason);
	}

	@Test
	@DisplayName("[createNoShowCase] Should Admit One Report With A Private Notice - When An Accepted Encounter Is Reported Twice")
	void shouldAdmitOneReportWithPrivateNoticeWhenAcceptedEncounterIsReportedTwice() throws Exception {
		clock.setInstant(Instant.parse("2026-12-04T18:00:00Z"));
		var chat = createChat();
		var stranger = player(null);
		var input = noShowReport(chat.interactionId());
		problem(send("POST", NO_SHOW_CASES, input, Map.of()), 401, "SESSION_REQUIRED");
		problem(send("POST", NO_SHOW_CASES, input, stranger.mobile()), 404, "INTERACTION_NOT_FOUND");
		problem(send("POST", NO_SHOW_CASES, input, reporter.mobile()), 409, "NO_SHOW_INTERACTION_INELIGIBLE");
		acceptNoShowInteraction(chat.interactionId(), reporter);
		problem(send("POST", NO_SHOW_CASES, Map.of("interactionId", chat.interactionId(), "reason", "Missed",
				"missedAt", clock.instant().plusSeconds(1).toString()), reporter.mobile()), 400, "INVALID_REQUEST");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.no_show_case", Long.class)).isZero();

		var first = http.sendAsync(request("POST", NO_SHOW_CASES, input, reporter.mobile()), HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(request("POST", NO_SHOW_CASES, input, reporter.mobile()), HttpResponse.BodyHandlers.ofString());
		var one = first.get(15, TimeUnit.SECONDS);
		var two = second.get(15, TimeUnit.SECONDS);
		assertThat(List.of(one.statusCode(), two.statusCode())).containsExactlyInAnyOrder(201, 409);
		var result = one.statusCode() == 201 ? one : two;
		problem(one.statusCode() == 409 ? one : two, 409, "NO_SHOW_ALREADY_REPORTED");
		var item = read(result, 201);
		String details = NO_SHOW_CASES + "/" + uuid(item);
		assertThat(result.headers().firstValue("Location")).contains(details);
		assertThat(item.path("reportedPlayerId").asText()).isEqualTo(author.id().toString());
		assertThat(Instant.parse(item.path("contestUntil").asText())).isEqualTo(Instant.parse("2026-12-11T18:00:00Z"));
		assertThat(Instant.parse(item.path("triageDueAt").asText())).isEqualTo(Instant.parse("2026-12-11T18:00:00Z"));
		assertThat(read(send("GET", details, null, author.mobile()), 200).path("reportReason").asText()).isEqualTo("Missed");
		problem(send("GET", details, null, stranger.mobile()), 404, "NO_SHOW_CASE_NOT_FOUND");
		assertThat(read(send("GET", NO_SHOW_CASES, null, stranger.mobile()), 200).path("items").values()).isEmpty();

		var inbox = read(send("GET", "/v1/notifications", null, currentNotifications(author)), 200).path("items").values();
		assertThat(inbox).singleElement().satisfies(notice -> {
			assertThat(notice.path("kind").asText()).isEqualTo(NO_SHOW_NOTICE);
			assertThat(notice.path("noShowCaseId").asText()).isEqualTo(uuid(item).toString());
			assertThat(notice.path("interactionId").isNull()).isTrue();
			assertThat(notice.has("reportReason")).isFalse();
		});
		assertThat(read(send("GET", "/v1/notifications", null, author.mobile()), 200).path("items").values()).isEmpty();
		assertThat(read(send("GET", "/v1/notifications", null, currentNotifications(stranger)), 200).path("items").values()).isEmpty();
	}

	@Test
	@DisplayName("[decideNoShowCase] Should Count Only The Moderator Decision - When A Contested Case Is Reviewed")
	void shouldCountOnlyModeratorDecisionWhenContestedCaseIsReviewed() throws Exception {
		var chat = createChat();
		acceptNoShowInteraction(chat.interactionId(), reporter);
		var report = Map.of("interactionId", chat.interactionId(), "missedAt", clock.instant().toString(), "reason", "Missed",
				"message", Map.of("messageId", chat.messageId(), "revision", 1));
		UUID id = uuid(read(send("POST", NO_SHOW_CASES, report, reporter.mobile()), 201));
		String participant = NO_SHOW_CASES + "/" + id;
		String staffCase = NO_SHOW_QUEUE + "/" + id;
		var moderator = player("MODERATION");
		var staff = web(moderator);
		var access = Map.of("reason", "Check the meeting agreement");
		var decision = Map.of("outcome", "CONFIRMED", "reason", "Reviewed both accounts");
		problem(send("POST", staffCase + "/evidence-accesses", access, web(reporter)), 403, "ROLE_FORBIDDEN");
		problem(send("POST", staffCase + "/decisions", decision, staff), 409, "NO_SHOW_STATE_CONFLICT");
		assertThat(read(send("GET", NO_SHOW_QUEUE, null, staff), 200).path("items").values()).singleElement()
				.satisfies(item -> assertThat(uuid(item)).isEqualTo(id));
		var triage = read(send("POST", staffCase + "/triage", Map.of("reason", "Review both statements"), staff), 200);
		assertThat(Instant.parse(triage.path("triagedAt").asText())).isEqualTo(START);
		problem(send("POST", staffCase + "/decisions", decision, staff), 409, "NO_SHOW_STATE_CONFLICT");
		problem(send("POST", participant + "/contest", Map.of("reason", "Unrelated"), reporter.mobile()), 403, "ACTION_FORBIDDEN");
		clock.setInstant(START.plus(Duration.ofDays(6)));
		var contested = read(send("POST", participant + "/contest", Map.of("reason", "I disagree"), author.mobile()), 200);
		assertThat(Instant.parse(contested.path("contestedAt").asText())).isEqualTo(clock.instant());
		problem(send("POST", participant + "/contest", Map.of("reason", "Retry"), author.mobile()), 409, "NO_SHOW_STATE_CONFLICT");
		assertThat(read(send("GET", participant, null, reporter.mobile()), 200).path("ownContestReason").isNull()).isTrue();
		assertThat(read(send("GET", participant, null, author.mobile()), 200).path("ownContestReason").asText()).isEqualTo("I disagree");
		assertThat(confirmedNoShows(author, staff)).isZero();

		var reviewed = read(send("POST", staffCase + "/evidence-accesses", access, staff), 200);
		assertThat(reviewed.path("reportMessage").path("text").asText()).isEqualTo("Original");
		assertThat(reviewed.path("contestReason").asText()).isEqualTo("I disagree");
		assertThat(reviewed.path("triagedBy").asText()).isEqualTo(moderator.id().toString());
		assertThat(jdbc.queryForObject("""
				select reason from buddyup.no_show_evidence_access where case_id = ? and actor_id = ?
				""", String.class, id, moderator.id())).isEqualTo("Check the meeting agreement");

		var first = http.sendAsync(request("POST", staffCase + "/decisions", decision, staff), HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(request("POST", staffCase + "/decisions", decision, staff), HttpResponse.BodyHandlers.ofString());
		assertThat(List.of(first.get(15, TimeUnit.SECONDS).statusCode(), second.get(15, TimeUnit.SECONDS).statusCode()))
				.containsExactlyInAnyOrder(200, 409);
		assertThat(confirmedNoShows(author, staff)).isEqualTo(1);
		assertThat(confirmedNoShows(reporter, staff)).isZero();
		assertThat(read(send("GET", participant, null, reporter.mobile()), 200).path("details").path("status").asText())
				.isEqualTo("CONFIRMED");
		assertThat(jdbc.queryForObject("""
				select decision_reason from buddyup.no_show_case where id = ? and decided_by = ?
				""", String.class, id, moderator.id())).isEqualTo("Reviewed both accounts");
		assertThat(jdbc.queryForObject("""
				select count(*) from buddyup.activity_notice where no_show_case_id = ? and publication_revision = 1
				""", Long.class, id)).isEqualTo(2);
	}

	@Test
	@DisplayName("[contestNoShowCase] Should Keep The Case Open Without A Count - When The Contest Deadline Passes Without Response")
	void shouldKeepCaseOpenWithoutCountWhenContestDeadlinePassesWithoutResponse() throws Exception {
		clock.setInstant(Instant.parse("2026-12-05T18:00:00Z"));
		var posting = createPublication("RECURRING_RECRUITMENT");
		UUID application = createApplication(posting);
		acceptNoShowInteraction(application, author);
		var item = read(send("POST", NO_SHOW_CASES, noShowReport(application), reporter.mobile()), 201);
		var id = uuid(item);
		var staff = web(player("MODERATION"));
		clock.setInstant(Instant.parse(item.path("triageDueAt").asText()));
		assertThat(clock.instant()).isEqualTo(Instant.parse("2026-12-11T18:00:00Z"));
		String staffCase = NO_SHOW_QUEUE + "/" + id;
		var untriaged = read(send("GET", NO_SHOW_QUEUE, null, staff), 200).path("items").get(0);
		assertThat(untriaged.path("triagedAt").isNull()).isTrue();
		read(send("POST", staffCase + "/triage", Map.of("reason", "Check the records"), staff), 200);
		clock.setInstant(Instant.parse(item.path("contestUntil").asText()));
		problem(send("POST", NO_SHOW_CASES + "/" + id + "/contest", Map.of("reason", "Late"), author.mobile()),
				409, "NO_SHOW_CONTEST_EXPIRED");
		var open = read(send("GET", NO_SHOW_CASES + "/" + id, null, author.mobile()), 200).path("details");
		assertThat(open.path("status").asText()).isEqualTo("OPEN");
		assertThat(open.path("contestedAt").isNull()).isTrue();
		assertThat(open.path("decidedAt").isNull()).isTrue();
		assertThat(confirmedNoShows(author, staff)).isZero();
		var dismissed = read(send("POST", staffCase + "/decisions", Map.of("outcome", "DISMISSED",
				"reason", "No evidence of an agreed encounter"), staff), 200);
		assertThat(dismissed.path("status").asText()).isEqualTo("DISMISSED");
		assertThat(confirmedNoShows(author, staff)).isZero();
	}

	private Map<String, Object> noShowReport(UUID interaction) {
		return Map.of("interactionId", interaction, "missedAt", clock.instant().toString(), "reason", "Missed");
	}

	private void acceptNoShowInteraction(UUID interaction, Player accepting) throws Exception {
		read(send("POST", "/v1/interactions/" + interaction + "/accept", null, accepting.mobile()), 200);
	}

	private long confirmedNoShows(Player player, Map<String, String> staff) throws Exception {
		return read(send("GET", "/v1/admin/moderation/no-show-counts/" + player.id(), null, staff), 200)
				.path("confirmedCount").asLong();
	}

	private Map<String, String> currentNotifications(Player account) {
		return Map.of("Authorization", account.mobile().get("Authorization"),
				"Accept", "application/vnd.buddyup.notifications.v2+json, application/problem+json");
	}

	private JsonNode createAvailability(Player account, String kind) throws Exception {
		return read(send("POST", "/v1/availabilities", Map.of("kind", kind, "gameIds", List.of(game)), account.mobile()), 201)
				.path("items").get(0);
	}

	private UUID createInvitation(Player inviter, JsonNode availability, String kind, JsonNode publication) throws Exception {
		var payload = publication == null ? Map.of("kind", kind, "gameId", game, "availabilityId", uuid(availability))
				: Map.of("kind", kind, "gameId", game, "availabilityId", uuid(availability), "publicationId", uuid(publication),
						"positionId", uuid(publication.path("positions").get(0)));
		return uuid(read(send("POST", "/v1/invitations", payload, inviter.mobile()), 201));
	}

	private UUID createApplication(JsonNode publication) throws Exception {
		return uuid(read(send("POST", "/v1/publications/" + uuid(publication) + "/applications",
				Map.of("positionIds", List.of(uuid(publication.path("positions").get(0)))), reporter.mobile()), 201));
	}

	private Chat createChat() throws Exception {
		var interaction = createInvitation(author, createAvailability(reporter, "SPOT_PLAYER"), "SPOT", null);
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
	private String actions(UUID id) { return QUEUE + "/" + id + "/actions"; }
	private Map<String, Object> action(String type) {
		return Map.of("id", UUID.randomUUID(), "type", type, "reason", "Review decision");
	}

	private int actionsFor(UUID id) {
		return jdbc.queryForObject("select count(*) from buddyup.moderation_action where report_id = ?", Integer.class, id);
	}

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
