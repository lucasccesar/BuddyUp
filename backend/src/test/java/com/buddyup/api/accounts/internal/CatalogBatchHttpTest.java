package com.buddyup.api.accounts.internal;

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

import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-registration-key-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test"})
class CatalogBatchHttpTest {
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String PASSWORD = "catalog-administration-test-password";
	private static final String BATCHES = "/v1/admin/catalog/batches";
	private static final String PUBLICATIONS = "/v1/publications";
	private static final String REASON = "Reviewed catalog changes";
	private static final Instant START = Instant.parse("2026-12-01T15:00:00Z");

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
	private UUID rawGame;
	private UUID rawMode;
	private UUID otherMode;
	private UUID game;
	private UUID mode;
	private Player editor;
	private Player publisher;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		source = "catalog-batch-" + UUID.randomUUID();
		rawGame = UUID.randomUUID();
		rawMode = UUID.randomUUID();
		otherMode = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active)
				values (?,?,'Original','original',true)
				""", source, rawGame);
		addMode(rawMode, "competitive");
		addMode(otherMode, "casual");
		game = publicId("games", rawGame);
		mode = publicId("game_modes", rawMode);
		editor = player(StaffRole.CATALOG);
		publisher = player(null);
	}

	@Test
	@DisplayName("[applyCatalogBatch] Should Close Only Affected Publications And Pending Requests - When A Reviewed Batch Disables A Mode")
	void shouldCloseOnlyAffectedPublicationsAndPendingRequestsWhenAReviewedBatchDisablesAMode() throws Exception {
		var spot = publication(publisher, mode, "SPOT_GROUP");
		var recurring = publication(publisher, mode, "RECURRING_RECRUITMENT");
		var guest = player(null);
		var confirmed = application(spot, guest);
		read(send("POST", interaction(confirmed) + "/accept", null, publisher), 200);
		var pending = application(recurring, guest);
		var invite = recurringInvitation(recurring, publisher, guest);
		var unaffected = publication(publisher, publicId("game_modes", otherMode), "SPOT_GROUP");
		var batch = stage("Updated game", false);
		var preview = get(BATCHES + "/" + batch, editor);
		assertThat(preview.path("batch").path("status").asText()).isEqualTo("READY");
		assertThat(preview.path("sources").get(0).asText()).isEqualTo(source);
		assertThat(preview.path("payload").isMissingNode()).isTrue();
		assertThat(gameName()).isEqualTo("Original");
		assertThat(get(publicationPath(recurring), publisher).path("status").asText()).isEqualTo("OPEN");

		var command = request("POST", BATCHES + "/" + batch + "/apply", Map.of("reason", REASON), editor);
		var first = http.sendAsync(command, HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(command, HttpResponse.BodyHandlers.ofString());
		var applied = read(first.get(20, TimeUnit.SECONDS), 200);
		assertThat(read(second.get(20, TimeUnit.SECONDS), 200)).isEqualTo(applied);
		assertThat(applied.path("batch").path("status").asText()).isEqualTo("APPLIED");
		assertThat(applied.path("batch").path("appliedBy").asText()).isEqualTo(editor.id().toString());
		assertThat(applied.path("batch").path("reason").asText()).isEqualTo(REASON);
		assertThat(gameName()).isEqualTo("Updated game");
		assertThat(modeActive()).isFalse();
		for (var affected : List.of(spot, recurring)) {
			var closed = get(publicationPath(affected), publisher);
			assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
			assertThat(closed.path("closeReason").asText()).isEqualTo("MODE_DISABLED");
		}
		assertThat(get(interaction(confirmed), guest).path("status").asText()).isEqualTo("ACCEPTED");
		for (var request : List.of(pending, invite)) {
			var closed = get(interaction(request), guest);
			assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
			assertThat(closed.path("closeReason").asText()).isEqualTo("MODE_DISABLED");
		}
		assertThat(get(publicationPath(unaffected), publisher).path("status").asText()).isEqualTo("OPEN");
		assertThat(get("/v1/games/" + game + "/modes", null).toString()).doesNotContain(mode.toString(), source);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.catalog_game_modes where source_catalog = ?",
				Long.class, source)).isEqualTo(2L);
	}

	@Test
	@DisplayName("[applyCatalogBatch] Should Close Publications Across Modes - When A Batch Disables Their Game")
	void shouldClosePublicationsAcrossModesWhenABatchDisablesTheirGame() throws Exception {
		var spot = publication(publisher, mode, "SPOT_GROUP");
		var recurring = publication(publisher, publicId("game_modes", otherMode), "RECURRING_RECRUITMENT");
		var batch = stage("Disabled game", true, rawGame, false);
		read(apply(batch, editor), 200);
		for (var affected : List.of(spot, recurring)) {
			var closed = get(publicationPath(affected), publisher);
			assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
			assertThat(closed.path("closeReason").asText()).isEqualTo("MODE_DISABLED");
		}
	}

	@Test
	@DisplayName("[applyCatalogBatch] Should Reject Invalid And Stale Previews - When They Could Overwrite The Catalog")
	void shouldRejectInvalidAndStalePreviewsWhenTheyCouldOverwriteTheCatalog() throws Exception {
		var invalid = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_import_batch
				    (id, filename, sha256, status, sources, preview, errors, base_revision)
				values (?, 'invalid.xlsx', repeat('a', 64), 'INVALID', '[]', '[]',
				        '[{"sheet":"games","row":2,"column":"id","reason":"invalid"}]', 0)
				""", invalid);
		assertThat(get(BATCHES + "/" + invalid, editor).path("errors").get(0).path("row").asInt()).isEqualTo(2);
		problem(apply(invalid, editor), 409, "CATALOG_BATCH_INVALID");
		var first = stage("First update", true);
		var stale = stage("Stale update", true);
		var history = get(BATCHES + "?limit=1", editor);
		assertThat(history.path("items").size()).isEqualTo(1);
		var next = get(BATCHES + "?limit=1&cursor=" + history.path("nextCursor").asText(), editor);
		assertThat(next.path("items").get(0).path("id").asText()).isNotEqualTo(history.path("items").get(0).path("id").asText());
		read(apply(first, editor), 200);
		problem(apply(stale, editor), 409, "CATALOG_PREVIEW_STALE");
		assertThat(gameName()).isEqualTo("First update");
		assertThat(get(BATCHES + "/" + stale, editor).path("batch").path("status").asText()).isEqualTo("READY");
		var repeat = stage("First update", true);
		assertThat(get(BATCHES + "/" + repeat, editor).path("preview").get(0).path("updated").asLong()).isZero();
		read(apply(repeat, editor), 200);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.catalog_games where source_catalog = ?",
				Long.class, source)).isEqualTo(1L);
	}

	@Test
	@DisplayName("[applyCatalogBatch] Should Roll Back All Changes - When A Mode Move Conflicts With An Existing Publication")
	void shouldRollBackAllChangesWhenAModeMoveConflictsWithAnExistingPublication() throws Exception {
		var movedGame = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active)
				values (?,?,'Another game','another',true)
				""", source, movedGame);
		var publication = publication(publisher, mode, "SPOT_GROUP");
		var batch = stage("Name that must roll back", true, movedGame);
		problem(apply(batch, editor), 409, "CATALOG_BATCH_CONFLICT");
		assertThat(gameName()).isEqualTo("Original");
		assertThat(get(publicationPath(publication), publisher).path("status").asText()).isEqualTo("OPEN");
		assertThat(get(BATCHES + "/" + batch, editor).path("batch").path("status").asText()).isEqualTo("READY");
	}

	@Test
	@DisplayName("[deactivateCatalogMode] Should Audit A Single Deactivation - When An Authorized Web Session Repeats The Command")
	void shouldAuditASingleDeactivationWhenAnAuthorizedWebSessionRepeatsTheCommand() throws Exception {
		var spot = publication(publisher, mode, "SPOT_GROUP");
		var moderator = player(StaffRole.MODERATION);
		var owner = player(StaffRole.OWNER);
		var path = "/v1/admin/catalog/modes/" + mode + "/deactivate";
		var command = Map.of("reason", REASON);
		problem(send("GET", BATCHES, null, null), 401, "SESSION_REQUIRED");
		problem(send("GET", BATCHES, null, publisher), 403, "ROLE_FORBIDDEN");
		problem(send("POST", path, command, moderator), 403, "ROLE_FORBIDDEN");
		problem(send("POST", path, command, new Player(owner.id(), owner.cookie(), "invalid")), 403, "CSRF_INVALID");
		assertThat(modeActive()).isTrue();
		assertThat(send("POST", path, command, owner).statusCode()).isEqualTo(204);
		assertThat(send("POST", path, command, editor).statusCode()).isEqualTo(204);
		assertThat(modeActive()).isFalse();
		assertThat(get(publicationPath(spot), publisher).path("closeReason").asText()).isEqualTo("MODE_DISABLED");
		assertThat(jdbc.queryForList("""
				select actor_id from buddyup.catalog_mode_audit where source_catalog = ? and mode_id = ? and reason = ?
				""", UUID.class, source, rawMode, REASON)).containsExactly(owner.id());
	}

	private UUID stage(String name, boolean active) {
		return stage(name, active, rawGame);
	}

	private UUID stage(String name, boolean active, UUID modeGame) {
		return stage(name, active, modeGame, true);
	}

	private UUID stage(String name, boolean active, UUID modeGame, boolean gameActive) {
		var gameRow = (ObjectNode) json.readTree(jdbc.queryForObject("""
				select to_jsonb(g)::text from buddyup.catalog_games g where source_catalog = ? and id = ?
				""", String.class, source, rawGame));
		var modeRow = (ObjectNode) json.readTree(jdbc.queryForObject("""
				select to_jsonb(m)::text from buddyup.catalog_game_modes m where source_catalog = ? and id = ?
				""", String.class, source, rawMode));
		gameRow.put("name", name);
		gameRow.put("is_active", gameActive);
		modeRow.put("is_active", active);
		modeRow.put("game_id", modeGame.toString());
		var payload = json.writeValueAsString(Map.of("games", List.of(gameRow), "game_modes", List.of(modeRow)));
		var id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_import_batch
				    (id, filename, sha256, status, sources, preview, errors, payload, base_revision)
				select ?, 'catalog.xlsx', repeat('b', 64), 'READY', jsonb_build_array(?::text),
				       buddyup.catalog_process_batch(?::jsonb, false), '[]', ?::jsonb, revision
				from buddyup.catalog_change_revision where singleton
				""", id, source, payload, payload);
		return id;
	}

	private void addMode(UUID id, String code) {
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,?,?,5,false,false,true)
				""", source, id, rawGame, code, code);
	}

	private UUID publicId(String type, UUID id) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, type, source, id);
	}

	private String gameName() {
		return jdbc.queryForObject("select name from buddyup.catalog_games where source_catalog = ? and id = ?",
				String.class, source, rawGame);
	}

	private boolean modeActive() {
		return Boolean.TRUE.equals(jdbc.queryForObject("select is_active from buddyup.catalog_game_modes where source_catalog = ? and id = ?",
				Boolean.class, source, rawMode));
	}

	private Player player(StaffRole role) throws Exception {
		var id = UUID.randomUUID();
		var email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id,email_normalized,email_verified_at,password_hash,state,created_at)
				values (?,?,?,?,'ACTIVE',?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		if (role != null) jdbc.update("insert into buddyup.account_staff_role (account_id,role) values (?,?)", id, role.name());
		var login = send("POST", "/v1/auth/login", Map.of("client", "WEB", "email", email, "password", PASSWORD), null);
		var cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
		return new Player(id, cookie, read(login, 200).path("session").path("csrfToken").asText());
	}

	private JsonNode publication(Player player, UUID selectedMode, String kind) throws Exception {
		return read(send("POST", PUBLICATIONS, Map.of("kind", kind, "gameId", game, "modeId", selectedMode,
				"positions", List.of(Map.of("quantity", 1))), player), 201);
	}

	private JsonNode application(JsonNode publication, Player actor) throws Exception {
		return read(send("POST", publicationPath(publication) + "/applications",
				Map.of("positionIds", List.of(id(publication.path("positions").get(0)))), actor), 201);
	}

	private JsonNode recurringInvitation(JsonNode publication, Player sender, Player guest) throws Exception {
		var availability = read(send("POST", "/v1/availabilities", Map.of("kind", "RECURRING_PLAYER", "gameIds", List.of(game)),
				guest), 201).path("items").get(0);
		return read(send("POST", "/v1/invitations", Map.of("kind", "RECURRING", "availabilityId", id(availability),
				"gameId", game, "publicationId", id(publication), "positionId", id(publication.path("positions").get(0))),
				sender), 201);
	}

	private HttpResponse<String> apply(UUID id, Player actor) throws Exception {
		return send("POST", BATCHES + "/" + id + "/apply", Map.of("reason", REASON), actor);
	}

	private static String id(JsonNode item) {
		return item.path("id").asText();
	}

	private static String publicationPath(JsonNode publication) {
		return PUBLICATIONS + "/" + id(publication);
	}

	private static String interaction(JsonNode item) {
		return "/v1/interactions/" + id(item);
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
		return http.send(request(method, path, body, actor), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest request(String method, String path, Object body, Player actor) {
		var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		if (!"GET".equals(method)) builder.header("Origin", ORIGIN);
		if (actor != null) builder.header("Cookie", actor.cookie()).header("X-CSRF-Token", actor.csrf());
		if (body != null) builder.header("Content-Type", "application/json");
		var payload = body == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
		return builder.method(method, payload).build();
	}

	private record Player(UUID id, String cookie, String csrf) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {
		@Bean
		@Primary
		TestClock catalogBatchClock() {
			return new TestClock(START);
		}
	}
}
