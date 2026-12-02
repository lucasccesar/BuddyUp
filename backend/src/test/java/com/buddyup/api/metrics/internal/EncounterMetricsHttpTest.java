package com.buddyup.api.metrics.internal;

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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.matchmaking.ConnectionAccepted;
import com.buddyup.api.matchmaking.ConnectionAccepted.Area;
import com.buddyup.api.matchmaking.ConnectionAccepted.FilledVacancy;
import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-metrics-secret-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test"})
class EncounterMetricsHttpTest {
	private static final Instant START = Instant.parse("2026-12-01T18:00:00Z");
	private static final String PASSWORD = "test-only-metrics-password";
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String METRICS = "/v1/admin/metrics/encounters";

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired TestClock clock;
	@Autowired JdbcTemplate jdbc;
	@Autowired PasswordEncoder passwords;
	@Autowired ObjectMapper json;
	@Autowired EncounterMetricsRecorder recorder;
	@Autowired TransactionTemplate transaction;

	private final HttpClient http = HttpClient.newHttpClient();
	private UUID game;
	private UUID mode;
	private Player owner;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		jdbc.update("delete from buddyup.metric_vacancy_first_fill");
		jdbc.update("delete from buddyup.metric_encounter_acceptance");
		var source = "metrics-" + UUID.randomUUID();
		UUID gameId = UUID.randomUUID();
		UUID modeId = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Metrics Game', 'metrics-game', true)
				""", source, gameId);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, team_size, uses_roles, is_ranked, is_active)
				values (?, ?, ?, 'Casual', 'casual', 5, false, false, true)
				""", source, modeId, gameId);
		game = catalogId("games", source, gameId);
		mode = catalogId("game_modes", source, modeId);
		owner = player();
	}

	@Test
	@DisplayName("[recordConnectionAccepted] Should Count Two Acceptances And One Vacancy - When A Direct Invitation And A Slot Are Accepted")
	void shouldCountTwoAcceptancesAndOneVacancyWhenDirectInvitationAndSlotAreAccepted() throws Exception {
		Player guest = player();
		Player applicant = player();
		var direct = inviteDirectly(owner, guest);
		var posting = publish(1);
		UUID application = apply(posting, applicant);
		accept(direct, guest);
		accept(application, owner);

		assertThat(acceptanceAreas(direct, application)).containsExactlyInAnyOrder("SPOT_PLAYER", "SPOT_GROUP");
		assertThat(fills(position(posting))).containsExactly(application);
		var event = new ConnectionAccepted(application, OffsetDateTime.now(clock), Area.SPOT_GROUP, applicant.id(),
				owner.id(), new FilledVacancy(position(posting), 1));
		transaction.executeWithoutResult(status -> recorder.recordConnectionAccepted(event));
		assertThat(acceptanceAreas(direct, application)).hasSize(2);
		assertThat(fills(position(posting))).containsExactly(application);
	}

	@Test
	@DisplayName("[recordConnectionAccepted] Should Count Two Acceptances And One Vacancy - When The Same Vacancy Is Filled Again")
	void shouldCountTwoAcceptancesAndOneVacancyWhenSameVacancyIsFilledAgain() throws Exception {
		var posting = publish(1);
		var first = player();
		UUID original = apply(posting, first);
		accept(original, owner);
		clock.setInstant(START.plusSeconds(60));
		send("POST", "/v1/interactions/" + original + "/leave", null, first, 200);

		UUID replacement = apply(posting, player());
		accept(replacement, owner);
		assertThat(acceptanceAreas(original, replacement)).containsExactly("SPOT_GROUP", "SPOT_GROUP");
		assertThat(fills(position(posting))).containsExactly(original);
		assertThat(jdbc.queryForObject("select occupied from buddyup.spot_publication_position where id = ?",
				Integer.class, position(posting))).isEqualTo(1);
	}

	@Test
	@DisplayName("[recordConnectionAccepted] Should Count Each Vacancy Separately - When A Position Has Two Slots")
	void shouldCountEachVacancySeparatelyWhenPositionHasTwoSlots() throws Exception {
		var posting = publish(2);
		UUID first = apply(posting, player());
		UUID second = apply(posting, player());
		accept(first, owner);
		accept(second, owner);
		assertThat(acceptanceAreas(first, second)).hasSize(2);
		assertThat(fills(position(posting))).containsExactly(first, second);
	}

	@Test
	@DisplayName("[getEncounterMetrics] Should Enforce Owner Access And Local Period Boundaries - When Reading Metrics By Area")
	void shouldEnforceOwnerAccessAndLocalPeriodBoundariesWhenReadingMetricsByArea() throws Exception {
		var admin = player("OWNER");
		String adminCookie = webCookie(admin);
		String moderatorCookie = webCookie(player("MODERATION"));
		String period = "?from=2026-12-01&to=2026-12-02";
		assertThat(read(getMetrics(period, null), 401).path("code").asText()).isEqualTo("SESSION_REQUIRED");
		assertThat(read(getMetrics(period, moderatorCookie), 403).path("code").asText()).isEqualTo("ROLE_FORBIDDEN");
		assertThat(read(getMetrics("?from=2026-12-02&to=2026-12-02", adminCookie), 400).path("code").asText())
				.isEqualTo("INVALID_REQUEST");
		assertThat(read(getMetrics(period + "&area=UNKNOWN", adminCookie), 400).path("code").asText())
				.isEqualTo("INVALID_REQUEST");
		assertThat(read(getMetrics("?from=2026-12-01", adminCookie), 400).path("code").asText()).isEqualTo("INVALID_REQUEST");
		assertThat(read(getMetrics(period, adminCookie), 200).path("returningPlayersWithin7Days").asLong()).isZero();

		var posting = publish(1);
		UUID application = apply(posting, player());
		accept(application, owner);
		var guest = player();
		clock.setInstant(Instant.parse("2026-12-02T03:00:00Z"));
		accept(inviteDirectly(owner, guest), guest);
		var totals = read(getMetrics(period, adminCookie), 200);
		assertThat(totals.path("acceptances").asLong()).isEqualTo(1);
		assertThat(totals.path("firstFilledVacancies").asLong()).isEqualTo(1);
		assertThat(read(getMetrics(period + "&area=SPOT_PLAYER", adminCookie), 200).path("acceptances").asLong()).isZero();
		var following = read(getMetrics("?from=2026-12-02&to=2026-12-03&area=SPOT_PLAYER", adminCookie), 200);
		assertThat(following.path("acceptances").asLong()).isEqualTo(1);
		assertThat(following.path("firstFilledVacancies").asLong()).isZero();
	}

	@Test
	@DisplayName("[getEncounterMetrics] Should Count Players Once Per Cumulative Window - When They Accept Again On Later Local Dates")
	void shouldCountPlayersOncePerCumulativeWindowWhenTheyAcceptAgainOnLaterLocalDates() throws Exception {
		var admin = player("OWNER");
		var day8Player = player();
		var day30Player = player();
		var day31Player = player();
		var outsideCohort = player();
		var posting = publish(3);
		for (var applicant : List.of(day8Player, day30Player, day31Player)) {
			accept(apply(posting, applicant), owner);
		}

		String cohort = "?from=2026-12-01&to=2026-12-02&area=SPOT_GROUP";
		recordDirectAcceptance(owner, outsideCohort, "2026-12-02T02:59:59Z");
		assertReturns(cohort, webCookie(admin), 0, 0);

		recordDirectAcceptance(outsideCohort, owner, "2026-12-09T02:59:59Z");
		recordDirectAcceptance(owner, outsideCohort, "2026-12-09T03:00:00Z");
		recordDirectAcceptance(day8Player, outsideCohort, "2026-12-09T03:00:00Z");
		recordDirectAcceptance(outsideCohort, day30Player, "2027-01-01T02:59:59Z");
		recordDirectAcceptance(day31Player, outsideCohort, "2027-01-01T03:00:00Z");
		String adminCookie = webCookie(admin);

		var totals = assertReturns(cohort, adminCookie, 1, 3);
		assertThat(totals.path("acceptances").asLong()).isEqualTo(3);
		assertThat(totals.path("firstFilledVacancies").asLong()).isEqualTo(3);
		assertReturns("?from=2026-12-08&to=2026-12-09&area=SPOT_PLAYER", adminCookie, 2, 2);
	}

	private JsonNode assertReturns(String query, String cookie, long within7Days, long within30Days) throws Exception {
		var totals = read(getMetrics(query, cookie), 200);
		assertThat(totals.path("returningPlayersWithin7Days").asLong()).isEqualTo(within7Days);
		assertThat(totals.path("returningPlayersWithin30Days").asLong()).isEqualTo(within30Days);
		return totals;
	}

	private void recordDirectAcceptance(Player initiator, Player recipient, String timestamp) {
		clock.setInstant(Instant.parse(timestamp));
		var event = new ConnectionAccepted(UUID.randomUUID(), OffsetDateTime.now(clock), Area.SPOT_PLAYER,
				initiator.id(), recipient.id(), null);
		transaction.executeWithoutResult(status -> recorder.recordConnectionAccepted(event));
	}

	private JsonNode publish(int quantity) throws Exception {
		return send("POST", "/v1/publications", Map.of("kind", "SPOT_GROUP", "gameId", game, "modeId", mode,
				"positions", List.of(Map.of("quantity", quantity))), owner, 201);
	}

	private UUID apply(JsonNode publication, Player applicant) throws Exception {
		return id(send("POST", "/v1/publications/" + id(publication) + "/applications",
				Map.of("positionIds", List.of(position(publication))), applicant, 201));
	}

	private UUID inviteDirectly(Player inviter, Player guest) throws Exception {
		var items = send("POST", "/v1/availabilities", Map.of("kind", "SPOT_PLAYER", "gameIds", List.of(game)),
				guest, 201).path("items");
		return id(send("POST", "/v1/invitations", Map.of("kind", "SPOT", "gameId", game, "availabilityId", id(items.get(0))),
				inviter, 201));
	}

	private void accept(UUID interaction, Player player) throws Exception {
		send("POST", "/v1/interactions/" + interaction + "/accept", null, player, 200);
	}

	private List<String> acceptanceAreas(UUID first, UUID second) {
		return jdbc.queryForList("select area from buddyup.metric_encounter_acceptance where interaction_id in (?, ?)",
				String.class, first, second);
	}

	private List<UUID> fills(UUID position) {
		return jdbc.queryForList("""
				select interaction_id from buddyup.metric_vacancy_first_fill where position_id = ? order by slot_number
				""", UUID.class, position);
	}

	private UUID position(JsonNode publication) {
		return id(publication.path("positions").get(0));
	}

	private UUID id(JsonNode node) {
		return UUID.fromString(node.path("id").asText());
	}

	private UUID catalogId(String table, String source, UUID id) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, table, source, id);
	}

	private Player player() throws Exception {
		return player(null);
	}

	private Player player(String role) throws Exception {
		UUID id = UUID.randomUUID();
		String email = id + "@example.test";
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, email, now, passwords.encode(PASSWORD), now);
		if (role != null) jdbc.update("insert into buddyup.account_staff_role (account_id, role) values (?, ?)", id, role);
		var login = send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", email,
				"password", PASSWORD, "rememberMe", true), null, 200);
		return new Player(id, email, login.path("sessionToken").asText());
	}

	private JsonNode send(String method, String path, Object body, Player player, int status) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
		if (player != null) request.header("Authorization", "Bearer " + player.token());
		if (body == null) request.method(method, HttpRequest.BodyPublishers.noBody());
		else request.header("Content-Type", "application/json")
				.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
		return read(http.send(request.build(), HttpResponse.BodyHandlers.ofString()), status);
	}

	private String webCookie(Player player) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/auth/login"))
				.timeout(Duration.ofSeconds(15)).header("Content-Type", "application/json").header("Origin", ORIGIN)
				.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("client", "WEB", "email",
						player.email(), "password", PASSWORD, "rememberMe", true))));
		var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
		read(response, 200);
		return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
	}

	private HttpResponse<String> getMetrics(String query, String cookie) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + METRICS + query)).timeout(Duration.ofSeconds(15));
		if (cookie != null) request.header("Cookie", cookie);
		return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private record Player(UUID id, String email, String token) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class MetricsClockConfiguration {
		@Bean
		@Primary
		TestClock metricsClock() {
			return new TestClock(START);
		}
	}
}
