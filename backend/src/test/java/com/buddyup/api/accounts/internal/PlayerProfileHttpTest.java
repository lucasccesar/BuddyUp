package com.buddyup.api.accounts.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlayerProfileHttpTest {
	private static final String WEB_ORIGIN = "https://buddyup.example.test";

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

	@DynamicPropertySource
	static void profileProperties(DynamicPropertyRegistry registry) {
		registry.add("buddyup.registration.code-key", () -> "test-only-registration-key-0123456789");
		registry.add("buddyup.accounts.web-origin", () -> WEB_ORIGIN);
	}

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired RegistrationSecrets secrets;

	private UUID playerId;
	private String token;
	private String source;
	private UUID gameId;
	private UUID pcId;
	private UUID consoleId;
	private UUID roleId;
	private UUID modeId;
	private UUID rankId;

	@BeforeEach
	void seed() {
		playerId = UUID.randomUUID();
		token = account(playerId);
		source = "profile-test-" + UUID.randomUUID();
		UUID rawGame = UUID.randomUUID();
		UUID rawPc = UUID.randomUUID();
		UUID rawConsole = UUID.randomUUID();
		UUID rawRole = UUID.randomUUID();
		UUID rawMode = UUID.randomUUID();
		UUID rawRankSet = UUID.randomUUID();
		UUID rawRank = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values (?, ?, 'Profile Game', 'profile-game', true)
				""", source, rawGame);
		jdbc.update("""
				insert into buddyup.catalog_platforms (source_catalog, id, name, slug, abbreviation)
				values (?, ?, 'PC', 'pc', 'PC'), (?, ?, 'Console', 'console', 'CON')
				""", source, rawPc, source, rawConsole);
		for (UUID platform : List.of(rawPc, rawConsole)) {
			jdbc.update("""
					insert into buddyup.catalog_game_platforms
					(source_catalog, game_id, platform_id, is_enabled) values (?, ?, ?, true)
					""", source, rawGame, platform);
		}
		jdbc.update("""
				insert into buddyup.catalog_game_roles
				(source_catalog, id, game_id, code, name, is_active)
				values (?, ?, ?, 'support', 'Support', true)
				""", source, rawRole, rawGame);
		jdbc.update("""
				insert into buddyup.catalog_rank_sets
				(source_catalog, id, game_id, name, code, is_active)
				values (?, ?, ?, 'Competitive', 'competitive', true)
				""", source, rawRankSet, rawGame);
		jdbc.update("""
				insert into buddyup.catalog_ranks
				(source_catalog, id, rank_set_id, code, name, sort_order, is_active)
				values (?, ?, ?, 'gold', 'Gold', 1, true)
				""", source, rawRank, rawRankSet);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				(source_catalog, id, game_id, rank_set_id, name, code, uses_roles, is_ranked, is_active)
				values (?, ?, ?, ?, 'Ranked', 'ranked', true, true, true)
				""", source, rawMode, rawGame, rawRankSet);
		gameId = publicId("games", rawGame);
		pcId = publicId("platforms", rawPc);
		consoleId = publicId("platforms", rawConsole);
		roleId = publicId("game_roles", rawRole);
		modeId = publicId("game_modes", rawMode);
		rankId = publicId("ranks", rawRank);
	}

	@Test
	@DisplayName("[updateProfile] Should Reject Nickname Conflict - When Only Letter Case Differs")
	void shouldRejectNicknameConflictWhenOnlyLetterCaseDiffers() throws Exception {
		UUID otherId = UUID.randomUUID();
		String otherToken = account(otherId);
		var first = send("PUT", "/v1/profiles/me", profile("PlayerOne"), token);
		assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
		var duplicate = send("PUT", "/v1/profiles/me", profile("playerone"), otherToken);
		assertProblem(duplicate, 409, "NICKNAME_UNAVAILABLE");
		assertThat(jdbc.queryForObject("select nickname from buddyup.player_profile where account_id = ?",
				String.class, otherId)).isEqualTo(otherId.toString());
	}

	@Test
	@DisplayName("[updateProfile] Should Validate Required Fields And Avatar URL - When Replacing General Data")
	void shouldValidateRequiredFieldsAndAvatarUrlWhenReplacingGeneralData() throws Exception {
		assertProblem(send("PUT", "/v1/profiles/me", Map.of("nickname", "player"), token),
				400, "VALIDATION_FAILED");
		String nickname = "Avatar" + playerId.toString().substring(0, 8);
		var insecure = new HashMap<>(profile(nickname));
		insecure.put("avatarUrl", "http://avatars.example.test/player.png");
		assertProblem(send("PUT", "/v1/profiles/me", insecure, token), 400, "VALIDATION_FAILED");
		var valid = send("PUT", "/v1/profiles/me", profile(nickname), token);
		assertThat(valid.statusCode()).as(valid.body()).isEqualTo(200);
		assertThat(json.readTree(valid.body()).path("avatarUrl").asText())
				.isEqualTo("https://avatars.example.test/player.png");
	}

	@Test
	@DisplayName("[updateProfile] Should Normalize Languages And Clear Optional Fields - When Values Are Replaced")
	void shouldNormalizeLanguagesAndClearOptionalFieldsWhenValuesAreReplaced() throws Exception {
		String nickname = "Normalize" + playerId.toString().substring(0, 8);
		var initial = send("PUT", "/v1/profiles/me", profile(nickname), token);
		assertThat(initial.statusCode()).isEqualTo(200);

		var replacement = new HashMap<String, Object>();
		replacement.put("name", "Player Test");
		replacement.put("nickname", nickname);
		replacement.put("region", "BR");
		replacement.put("languages", List.of("pt-br", "pt-BR", "en-us"));
		replacement.put("bio", null);
		replacement.put("avatarUrl", null);
		var updated = send("PUT", "/v1/profiles/me", replacement, token);
		assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
		var body = json.readTree(updated.body());
		assertThat(body.path("languages").toString()).isEqualTo("[\"en-US\",\"pt-BR\"]");
		assertThat(body.path("bio").isNull()).isTrue();
		assertThat(body.path("avatarUrl").isNull()).isTrue();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.profile_language where profile_id = ?",
				Integer.class, playerId)).isEqualTo(2);
	}

	@Test
	@DisplayName("[saveGame] Should Keep One Game Profile With Independent Identifiers - When Two Platforms Are Supplied")
	void shouldKeepOneGameProfileWithIndependentIdentifiersWhenTwoPlatformsAreSupplied() throws Exception {
		var response = send("PUT", "/v1/profiles/me/games/" + gameId, gameBody("Riot#PC", "Riot#Console"), token);
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		var body = json.readTree(response.body());
		assertThat(body.path("platforms").size()).isEqualTo(2);
		assertThat(body.path("platforms").get(0).path("gameIdentifier").asText()).isEqualTo("Riot#PC");
		assertThat(body.path("platforms").get(1).path("gameIdentifier").asText()).isEqualTo("Riot#Console");
		assertThat(body.path("roleIds").get(0).asText()).isEqualTo(roleId.toString());
		assertThat(body.path("metrics").get(0).path("rankId").asText()).isEqualTo(rankId.toString());
		assertThat(jdbc.queryForObject("select count(*) from buddyup.player_game_profile where account_id = ?",
				Integer.class, playerId)).isEqualTo(1);

		var replacement = send("PUT", "/v1/profiles/me/games/" + gameId,
				gameBody("Updated#PC", "Updated#Console"), token);
		assertThat(replacement.statusCode()).as(replacement.body()).isEqualTo(200);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.player_game_profile where account_id = ?",
				Integer.class, playerId)).isEqualTo(1);
		assertThat(jdbc.queryForObject("""
				select count(*) from buddyup.player_game_platform where game_identifier like 'Updated%'
				and profile_id in (select id from buddyup.player_game_profile where account_id = ?)
				""", Integer.class, playerId)).isEqualTo(2);
		var own = send("GET", "/v1/profiles/me", null, token);
		assertThat(own.statusCode()).isEqualTo(200);
		assertThat(json.readTree(own.body()).path("games").size()).isEqualTo(1);
	}

	@Test
	@DisplayName("[saveGame] Should Preserve Existing Game Profile - When A Catalog Reference Is Invalid")
	void shouldPreserveExistingGameProfileWhenCatalogReferenceIsInvalid() throws Exception {
		assertThat(send("PUT", "/v1/profiles/me/games/" + gameId,
				gameBody("Riot#PC", "Riot#Console"), token).statusCode()).isEqualTo(200);
		var invalid = Map.of("platforms", List.of(
				Map.of("platformId", pcId, "gameIdentifier", "Changed#PC", "primary", true),
				Map.of("platformId", UUID.randomUUID(), "gameIdentifier", "Changed#Other", "primary", false)),
				"roleIds", List.of(roleId), "metrics", List.of());
		assertProblem(send("PUT", "/v1/profiles/me/games/" + gameId, invalid, token),
				400, "VALIDATION_FAILED");
		var persisted = send("GET", "/v1/profiles/me/games/" + gameId, null, token);
		assertThat(json.readTree(persisted.body()).path("platforms").get(0).path("gameIdentifier").asText())
				.isEqualTo("Riot#PC");
	}

	@Test
	@DisplayName("[saveGame] Should Reject Rank Outside Mode - When Catalog Link Changes")
	void shouldRejectRankOutsideModeWhenCatalogLinkChanges() throws Exception {
		assertThat(send("PUT", "/v1/profiles/me/games/" + gameId,
				gameBody("Riot#PC", "Riot#Console"), token).statusCode()).isEqualTo(200);
		UUID otherRankSet = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_rank_sets
				(source_catalog, id, game_id, name, code, is_active)
				select ?, ?, id, 'Other', 'other', true from buddyup.catalog_games
				where source_catalog = ?
				""", source, otherRankSet, source);
		jdbc.update("update buddyup.catalog_ranks set rank_set_id = ? where source_catalog = ?",
				otherRankSet, source);
		assertProblem(send("PUT", "/v1/profiles/me/games/" + gameId,
				gameBody("Changed#PC", "Changed#Console"), token), 400, "VALIDATION_FAILED");
		var persisted = send("GET", "/v1/profiles/me/games/" + gameId, null, token);
		assertThat(json.readTree(persisted.body()).path("platforms").get(0).path("gameIdentifier").asText())
				.isEqualTo("Riot#PC");
	}

	@Test
	@DisplayName("[saveGame] Should Reject Missing Data And Unknown Game - When Creating A Profile")
	void shouldRejectMissingDataAndUnknownGameWhenCreatingProfile() throws Exception {
		assertProblem(send("PUT", "/v1/profiles/me/games/" + gameId,
				Map.of("platforms", List.of(), "roleIds", List.of(), "metrics", List.of()), token),
				400, "VALIDATION_FAILED");
		assertProblem(send("PUT", "/v1/profiles/me/games/" + UUID.randomUUID(),
				gameBody("Riot#PC", "Riot#Console"), token), 404, "GAME_NOT_FOUND");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.player_game_profile where account_id = ?",
				Integer.class, playerId)).isZero();
	}

	@Test
	@DisplayName("[saveGame] Should Require Exactly One Primary Platform - When Saving Game Data")
	void shouldRequireExactlyOnePrimaryPlatformWhenSavingGameData() throws Exception {
		for (var body : List.of(gameBodyWithPrimary(false, false), gameBodyWithPrimary(true, true))) {
			assertProblem(send("PUT", "/v1/profiles/me/games/" + gameId, body, token),
					400, "VALIDATION_FAILED");
		}
		assertThat(jdbc.queryForObject("select count(*) from buddyup.player_game_profile where account_id = ?",
				Integer.class, playerId)).isZero();
	}

	@Test
	@DisplayName("[saveGame] Should Reject Insecure Stats URL - When Saving A Platform")
	void shouldRejectInsecureStatsUrlWhenSavingAPlatform() throws Exception {
		var body = Map.of("platforms", List.of(
				Map.of("platformId", pcId, "gameIdentifier", "Riot#PC", "primary", true,
						"statsUrl", "http://stats.example.test/player")),
				"roleIds", List.of(roleId), "metrics", List.of());
		assertProblem(send("PUT", "/v1/profiles/me/games/" + gameId, body, token),
				400, "VALIDATION_FAILED");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.player_game_profile where account_id = ?",
				Integer.class, playerId)).isZero();
	}

	@Test
	@DisplayName("[ownProfile] Should Require Session And Protect Commands - When A Browser Or Stranger Calls")
	void shouldRequireSessionAndProtectCommandsWhenBrowserOrStrangerCalls() throws Exception {
		assertProblem(send("GET", "/v1/profiles/me", null, null), 401, "SESSION_REQUIRED");
		assertProblem(send("PUT", "/v1/profiles/me", profile("Changed"), null), 401, "SESSION_REQUIRED");
		UUID other = UUID.randomUUID();
		account(other);
		assertProblem(send("GET", "/v1/profiles/" + other, null, null), 401, "SESSION_REQUIRED");
		var visible = send("GET", "/v1/profiles/" + other, null, token);
		assertThat(visible.statusCode()).isEqualTo(200);
		assertThat(json.readTree(visible.body()).path("playerId").asText()).isEqualTo(other.toString());
	}

	@Test
	@DisplayName("[updateProfile] Should Require Trusted Origin And CSRF Proof - When Using A Browser Session")
	void shouldRequireTrustedOriginAndCsrfProofWhenUsingBrowserSession() throws Exception {
		String webToken = secrets.newProof();
		jdbc.update("""
				insert into buddyup.account_session
				(id, account_id, token_digest, channel, remember_me, session_epoch, last_seen_at)
				values (?, ?, ?, 'WEB', false, 0, now())
				""", UUID.randomUUID(), playerId, secrets.proofDigest(webToken));
		String cookie = "__Host-buddyup_session=" + webToken;
		String csrf = secrets.proofDigest("web-csrf:" + webToken);
		var body = profile("Web" + playerId.toString().substring(0, 8));
		assertProblem(send("PUT", "/v1/profiles/me", body, null,
				Map.of("Cookie", cookie, "Origin", WEB_ORIGIN)), 403, "CSRF_INVALID");
		assertProblem(send("PUT", "/v1/profiles/me", body, null,
				Map.of("Cookie", cookie, "Origin", "https://other.example.test", "X-CSRF-Token", csrf)),
				403, "ORIGIN_FORBIDDEN");
		assertThat(send("PUT", "/v1/profiles/me", body, null,
				Map.of("Cookie", cookie, "Origin", WEB_ORIGIN, "X-CSRF-Token", csrf)).statusCode())
				.isEqualTo(200);
	}

	@Test
	@DisplayName("[removeGame] Should Remove Platforms And Metrics - When Game Profile Is Deleted")
	void shouldRemovePlatformsAndMetricsWhenGameProfileIsDeleted() throws Exception {
		assertThat(send("PUT", "/v1/profiles/me/games/" + gameId,
				gameBody("Riot#PC", "Riot#Console"), token).statusCode()).isEqualTo(200);
		jdbc.update("update buddyup.catalog_games set is_active = false where source_catalog = ?", source);
		assertThat(send("DELETE", "/v1/profiles/me/games/" + gameId, null, token).statusCode()).isEqualTo(204);
		assertProblem(send("GET", "/v1/profiles/me/games/" + gameId, null, token),
				404, "GAME_PROFILE_NOT_FOUND");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.player_mode_metric where source_catalog = ?",
				Integer.class, source)).isZero();
	}

	private String account(UUID id) {
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, state, created_at)
				values (?, ?, now(), 'ACTIVE', now())
				""", id, id + "@example.test");
		jdbc.update("""
				insert into buddyup.player_profile
				(account_id, display_name, nickname, nickname_key, country_or_region_code)
				values (?, 'Player', ?, ?, 'BR')
				""", id, id.toString(), id.toString());
		jdbc.update("insert into buddyup.profile_language (profile_id, language_code) values (?, 'pt-BR')", id);
		String sessionToken = secrets.newProof();
		jdbc.update("""
				insert into buddyup.account_session
				(id, account_id, token_digest, channel, remember_me, session_epoch, last_seen_at)
				values (?, ?, ?, 'MOBILE', false, 0, now())
				""", UUID.randomUUID(), id, secrets.proofDigest(sessionToken));
		return sessionToken;
	}

	private Map<String, Object> profile(String nickname) {
		return Map.of("name", "Player Test", "nickname", nickname, "region", "BR",
				"languages", List.of("pt-BR", "en-US"), "bio", "Hello",
				"avatarUrl", "https://avatars.example.test/player.png");
	}

	private Map<String, Object> gameBody(String pcIdentifier, String consoleIdentifier) {
		return Map.of("platforms", List.of(
				Map.of("platformId", pcId, "gameIdentifier", pcIdentifier, "primary", true,
						"statsUrl", "https://stats.example.test/pc"),
				Map.of("platformId", consoleId, "gameIdentifier", consoleIdentifier, "primary", false)),
				"roleIds", List.of(roleId), "metrics", List.of(Map.of("modeId", modeId, "platformId", pcId,
						"contextCode", "ranked", "metricType", "rank", "rankId", rankId)));
	}

	private Map<String, Object> gameBodyWithPrimary(boolean pcPrimary, boolean consolePrimary) {
		return Map.of("platforms", List.of(
				Map.of("platformId", pcId, "gameIdentifier", "Riot#PC", "primary", pcPrimary),
				Map.of("platformId", consoleId, "gameIdentifier", "Riot#Console", "primary", consolePrimary)),
				"roleIds", List.of(roleId), "metrics", List.of());
	}

	private UUID publicId(String type, UUID rawId) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?, ?, ?)::text)::uuid",
				UUID.class, type, source, rawId);
	}

	private HttpResponse<String> send(String method, String path, Object body, String bearer) throws Exception {
		return send(method, path, body, bearer, Map.of());
	}

	private HttpResponse<String> send(String method, String path, Object body, String bearer,
			Map<String, String> headers) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.timeout(Duration.ofSeconds(15));
		if (bearer != null) request.header("Authorization", "Bearer " + bearer);
		if (body != null) request.header("Content-Type", "application/json");
		headers.forEach(request::header);
		request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
		return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private void assertProblem(HttpResponse<String> response, int status, String code) throws Exception {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		assertThat(json.readTree(response.body()).path("code").asText()).isEqualTo(code);
	}
}
