package com.buddyup.api.accounts.internal;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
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
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=social-test-registration-key-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test",
		"buddyup.social.callback-base-url=https://buddyup.example.test",
		"buddyup.social.web-return-url=https://buddyup.example.test/login/return",
		"buddyup.social.mobile-return-url=buddyup://login/return",
		"buddyup.social.google.client-id=google-test-client",
		"buddyup.social.google.client-secret=google-test-secret",
		"buddyup.social.apple.client-id=apple-test-client",
		"buddyup.social.apple.client-secret=apple-test-secret"})
class SocialAccessHttpTest {
	private static final Instant START = Instant.parse("2026-12-01T13:00:00Z");
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String PASSWORD = "verified-account-test-password";
	private static final String ROOT = "/v1/auth/social/";
	private static final String IDENTITIES = "/v1/accounts/me/login-identities/";
	private static final String SESSION = "/v1/auth/session";
	private static final String REAUTH = "/v1/auth/reauthentications";
	private static final String COMPLETION = "/v1/accounts/me/profile-completion";

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired TestClock clock;
	@Autowired ProviderStub provider;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeEach
	void resetClock() {
		clock.setInstant(START);
	}

	@Test
	@DisplayName("[loginWithProvider] Should Preserve The Account And Roles - When Google Verifies An Existing Gmail Address")
	void shouldPreserveTheAccountAndRolesWhenGoogleVerifiesAnExistingGmailAddress() throws Exception {
		String email = address("gmail.com");
		var account = emailAccount(email, true);
		jdbc.update("insert into buddyup.account_staff_role (account_id, role) values (?, 'CATALOG')", account);
		var proof = providerProof("google", "WEB", subject(), email);
		var response = socialLogin("google", "WEB", proof);
		var result = read(response, 200);
		assertThat(result.path("session").path("accountId").asText()).isEqualTo(account.toString());
		assertThat(result.path("session").path("roles").get(0).asText()).isEqualTo("CATALOG");
		assertThat(result.path("session").path("csrfToken").asText()).isNotBlank();
		assertThat(result.has("sessionToken")).isFalse();
		assertThat(response.headers().firstValue("Set-Cookie").orElseThrow())
				.contains("__Host-buddyup_session=", "HttpOnly", "Secure", "SameSite=Lax");
		assertThat(countLinks(account)).isEqualTo(1);
		problem(socialLogin("google", "WEB", proof), 401, "AUTHENTICATION_FAILED");
	}

	@Test
	@DisplayName("[loginWithProvider] Should Require Account Proof - When A Matching Address Does Not Permit Automatic Linking")
	void shouldRequireAccountProofWhenAMatchingAddressDoesNotPermitAutomaticLinking() throws Exception {
		String external = address("example.test");
		String unverified = address("gmail.com");
		var account = emailAccount(external, true);
		var other = emailAccount(unverified, false);
		for (var providerName : List.of("google", "apple")) {
			var proof = providerProof(providerName, "MOBILE", subject(), external);
			var rejected = socialLogin(providerName, "MOBILE", proof);
			problem(rejected, 409, "ACCOUNT_PROOF_REQUIRED");
			assertThat(rejected.headers().firstValue("Set-Cookie")).isEmpty();
		}
		problem(socialLogin("google", "MOBILE", providerProof("google", "MOBILE", subject(), unverified)),
				409, "ACCOUNT_PROOF_REQUIRED");
		assertThat(countLinks(account)).isZero();
		assertThat(countLinks(other)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from buddyup.account_session where account_id in (?, ?)",
				Integer.class, account, other)).isZero();
	}

	@Test
	@DisplayName("[linkLoginIdentity] Should Preserve Ownership - When Linking Requires A Fresh Session Bound Proof")
	void shouldPreserveOwnershipWhenLinkingRequiresAFreshSessionBoundProof() throws Exception {
		String email = address("example.test");
		String secondEmail = address("example.test");
		var owner = emailAccount(email, true);
		var other = emailAccount(secondEmail, true);
		String firstSession = passwordLogin(email);
		String secondSession = passwordLogin(secondEmail);
		String identity = subject();
		String proof = providerProof("apple", "MOBILE", identity, email);
		String reauth = reauthenticate(firstSession, "LINK_IDENTITY", "password", PASSWORD);
		problem(link("apple", secondSession, proof, reauth), 403, "REAUTHENTICATION_REQUIRED");
		assertThat(link("apple", firstSession, proof, reauth).statusCode()).isEqualTo(204);
		String repeated = providerProof("apple", "MOBILE", identity, email);
		problem(link("apple", firstSession, repeated, reauth), 403, "REAUTHENTICATION_REQUIRED");
		var otherReauth = reauthenticate(secondSession, "LINK_IDENTITY", "password", PASSWORD);
		problem(link("apple", secondSession, repeated, otherReauth), 409, "IDENTITY_ALREADY_LINKED");
		assertThat(countLinks(owner)).isEqualTo(1);
		assertThat(countLinks(other)).isZero();
		var login = read(socialLogin("apple", "MOBILE", providerProof("apple", "MOBILE", identity, secondEmail)), 200);
		assertThat(login.path("session").path("accountId").asText()).isEqualTo(owner.toString());
	}

	@Test
	@DisplayName("[linkLoginIdentity] Should Link The Identity Once - When Two Accounts Try To Claim It Concurrently")
	void shouldLinkTheIdentityOnceWhenTwoAccountsTryToClaimItConcurrently() throws Exception {
		var firstEmail = address("example.test");
		var secondEmail = address("example.test");
		var first = emailAccount(firstEmail, true);
		var second = emailAccount(secondEmail, true);
		String firstSession = passwordLogin(firstEmail);
		String secondSession = passwordLogin(secondEmail);
		String firstReauth = reauthenticate(firstSession, "LINK_IDENTITY", "password", PASSWORD);
		String secondReauth = reauthenticate(secondSession, "LINK_IDENTITY", "password", PASSWORD);
		String identity = subject();
		String firstProof = providerProof("apple", "MOBILE", identity, null);
		String secondProof = providerProof("apple", "MOBILE", identity, null);
		var results = concurrently(() -> link("apple", firstSession, firstProof, firstReauth),
				() -> link("apple", secondSession, secondProof, secondReauth));
		assertThat(results.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(204, 409);
		var a = results.getFirst();
		problem(a.statusCode() == 409 ? a : results.getLast(), 409, "IDENTITY_ALREADY_LINKED");
		assertThat(countLinks(a.statusCode() == 204 ? first : second)).isEqualTo(1);
		assertThat(countLinks(a.statusCode() == 204 ? second : first)).isZero();
	}

	@Test
	@DisplayName("[createReauthentication] Should Consume A Provider Proof Once - When Linking And Reauthenticating Concurrently")
	void shouldConsumeAProviderProofOnceWhenLinkingAndReauthenticatingConcurrently() throws Exception {
		String email = address("gmail.com");
		var account = emailAccount(email, true);
		String identity = subject();
		var login = read(socialLogin("google", "MOBILE", providerProof("google", "MOBILE", identity, email)), 200);
		String token = login.path("sessionToken").asText();
		String proof = providerProof("google", "MOBILE", identity, email);
		String fresh = reauthenticate(token, "LINK_IDENTITY", "password", PASSWORD);
		var results = concurrently(() -> link("google", token, proof, fresh), () -> send("POST", REAUTH,
				Map.of("purpose", "UNLINK_IDENTITY", "providerProof", proof), token, Map.of()));
		assertThat(results.stream().filter(result -> result.statusCode() == 401)).hasSize(1);
		assertThat(results.stream().filter(result -> result.statusCode() == 204 || result.statusCode() == 200)).hasSize(1);
		assertThat(countLinks(account)).isEqualTo(1);
	}

	@Test
	@DisplayName("[unlinkLoginIdentity] Should Protect The Last Login Method - When Apple Is The Only Credential")
	void shouldProtectTheLastLoginMethodWhenAppleIsTheOnlyCredential() throws Exception {
		String email = address("privaterelay.appleid.com");
		String identity = subject();
		var initial = read(socialLogin("apple", "MOBILE", providerProof("apple", "MOBILE", identity, email)), 200);
		var context = initial.path("session");
		String token = initial.path("sessionToken").asText();
		UUID account = UUID.fromString(context.path("accountId").asText());
		assertThat(context.path("accountStage").asText()).isEqualTo("PROFILE_REQUIRED");
		problem(send("GET", "/v1/profiles/me", null, token, Map.of()), 403, "PROFILE_REQUIRED");
		assertThat(send("POST", COMPLETION, Map.of("name", "Test Player", "nickname", subject(), "region", "BR",
				"languages", List.of("pt-BR"), "confirmsAdultAge", true), token, Map.of()).statusCode()).isEqualTo(204);
		assertThat(read(send("GET", SESSION, null, token, Map.of()), 200).path("accountStage").asText()).isEqualTo("ACTIVE");
		String unlinkProof = providerProof("apple", "MOBILE", identity, null);
		String unlink = reauthenticate(token, "UNLINK_IDENTITY", "providerProof", unlinkProof);
		problem(send("DELETE", IDENTITIES + "apple", null, token, reauthHeader(unlink)), 409, "LAST_LOGIN_METHOD");
		assertThat(countLinks(account)).isEqualTo(1);
		String setup = reauthenticate(token, "SET_PASSWORD", "providerProof", providerProof("apple", "MOBILE", identity, null));
		assertThat(send("PUT", "/v1/accounts/me/password", Map.of("password", PASSWORD), token, reauthHeader(setup)).statusCode())
				.isEqualTo(204);
		assertThat(send("DELETE", IDENTITIES + "apple", null, token, reauthHeader(unlink)).statusCode()).isEqualTo(204);
		assertThat(countLinks(account)).isZero();
		assertThat(read(send("GET", SESSION, null, passwordLogin(email), Map.of()), 200).path("accountId").asText())
				.isEqualTo(account.toString());
	}

	@Test
	@DisplayName("[deleteAccount] Should Release The Login Identity - When The Account Confirms With A Linked Provider")
	void shouldReleaseTheLoginIdentityWhenTheAccountConfirmsWithALinkedProvider() throws Exception {
		String email = address("privaterelay.appleid.com");
		String identity = subject();
		var initial = read(socialLogin("apple", "MOBILE", providerProof("apple", "MOBILE", identity, email)), 200);
		String token = initial.path("sessionToken").asText();
		String oldId = initial.path("session").path("accountId").asText();
		assertThat(send("POST", COMPLETION, Map.of("name", "Test Player", "nickname", subject(), "region", "BR",
				"languages", List.of("pt-BR"), "confirmsAdultAge", true), token, Map.of()).statusCode()).isEqualTo(204);
		String fresh = reauthenticate(token, "DELETE_ACCOUNT", "providerProof", providerProof("apple", "MOBILE", identity, null));
		var deletions = concurrently(() -> send("DELETE", "/v1/accounts/me", null, token, reauthHeader(fresh)),
				() -> send("DELETE", "/v1/accounts/me", null, token, reauthHeader(fresh)));
		assertThat(deletions.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(204, 401);
		problem(deletions.stream().filter(response -> response.statusCode() == 401).findFirst().orElseThrow(), 401, "SESSION_REVOKED");
		problem(send("GET", SESSION, null, token, Map.of()), 401, "SESSION_REVOKED");
		assertThat(countLinks(UUID.fromString(oldId))).isZero();
		var returned = read(socialLogin("apple", "MOBILE", providerProof("apple", "MOBILE", identity, email)), 200).path("session");
		assertThat(returned.path("accountId").asText()).isNotEqualTo(oldId);
		assertThat(returned.path("accountStage").asText()).isEqualTo("PROFILE_REQUIRED");
	}

	@Test
	@DisplayName("[exchangeSocialAuthorization] Should Reject Uncorrelated Or Invalid Responses - When Verifier, Channel Or Signed Claims Differ")
	void shouldRejectUncorrelatedOrInvalidResponsesWhenVerifierChannelOrSignedClaimsDiffer() throws Exception {
		var flow = start("google", "MOBILE");
		String code = subject();
		problem(callback(flow, code, "invalid"), 401, "AUTHENTICATION_FAILED");
		assertThat(callback(flow, code, flow.state()).statusCode()).isEqualTo(303);
		problem(callback(flow, code, flow.state()), 401, "AUTHENTICATION_FAILED");
		problem(exchange(flow, code, flow.verifier() + "a", "MOBILE"), 401, "AUTHENTICATION_FAILED");
		problem(exchange(flow, code, flow.verifier(), "WEB"), 401, "AUTHENTICATION_FAILED");
		provider.respond(flow, code, subject(), address("gmail.com"), "wrong-nonce", "google-test-client", START.plusSeconds(180));
		problem(exchange(flow, code, flow.verifier(), "MOBILE"), 401, "AUTHENTICATION_FAILED");
		problem(exchange(flow, code, flow.verifier(), "MOBILE"), 401, "AUTHENTICATION_FAILED");
		var apple = start("apple", "MOBILE");
		String appleCode = subject();
		assertThat(callback(apple, appleCode, apple.state()).statusCode()).isEqualTo(303);
		provider.respond(apple, appleCode, subject(), null, apple.nonce(), "wrong-audience", START.plusSeconds(180));
		problem(exchange(apple, appleCode, apple.verifier(), "MOBILE"), 401, "AUTHENTICATION_FAILED");
		var untrusted = start("google", "MOBILE");
		String untrustedCode = subject();
		assertThat(callback(untrusted, untrustedCode, untrusted.state()).statusCode()).isEqualTo(303);
		provider.respondWithUntrustedSignature(untrusted, untrustedCode);
		problem(exchange(untrusted, untrustedCode, untrusted.verifier(), "MOBILE"), 401, "AUTHENTICATION_FAILED");
		String proof = providerProof("google", "MOBILE", subject(), address("gmail.com"));
		clock.setInstant(START.plus(Duration.ofMinutes(5)));
		problem(socialLogin("google", "MOBILE", proof), 401, "AUTHENTICATION_FAILED");
	}

	private Flow start(String name, String channel) throws Exception {
		String verifier = subject() + subject();
		String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
				.digest(verifier.getBytes(StandardCharsets.UTF_8)));
		var result = read(send("POST", ROOT + name + "/flows", Map.of("client", channel, "codeChallenge", challenge), null,
				origin(channel)), 200);
		var params = parameters(URI.create(result.path("authorizationUrl").asText()).getRawQuery());
		assertThat(params.get("redirect_uri")).isEqualTo(ORIGIN + ROOT + name + "/callback");
		if (name.equals("google")) {
			assertThat(params).containsEntry("code_challenge", challenge).containsEntry("code_challenge_method", "S256");
		} else {
			assertThat(params).containsEntry("response_mode", "form_post");
		}
		return new Flow(name, result.path("flowId").asText(), params.get("state"), params.get("nonce"), verifier);
	}

	private HttpResponse<String> callback(Flow flow, String code, String state) throws Exception {
		String fields = "state=" + state + "&code=" + URLEncoder.encode(code, StandardCharsets.UTF_8);
		String route = ROOT + flow.provider() + "/callback";
		if (flow.provider().equals("google")) return send("GET", route + "?" + fields, null, null, Map.of());
		return http.send(request(route).header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(fields)).build(), HttpResponse.BodyHandlers.ofString());
	}

	private String providerProof(String name, String channel, String identity, String email) throws Exception {
		var flow = start(name, channel);
		String code = subject() + "+/=";
		provider.respond(flow, code, identity, email, flow.nonce(), name + "-test-client", clock.instant().plusSeconds(180));
		var returned = callback(flow, code, flow.state());
		assertThat(returned.statusCode()).isEqualTo(303);
		assertThat(returned.headers().firstValue("Referrer-Policy")).contains("no-referrer");
		var destination = URI.create(returned.headers().firstValue("Location").orElseThrow());
		assertThat(destination.getHost()).isEqualTo(channel.equals("WEB") ? "buddyup.example.test" : "login");
		assertThat(parameters(destination.getRawFragment())).containsEntry("flowId", flow.id()).containsEntry("exchangeCode", code);
		return read(exchange(flow, code, flow.verifier(), channel), 200).path("providerProof").asText();
	}

	private HttpResponse<String> exchange(Flow flow, String code, String verifier, String channel) throws Exception {
		return send("POST", ROOT + flow.provider() + "/proofs", Map.of("flowId", flow.id(), "exchangeCode", code,
				"codeVerifier", verifier), null, origin(channel));
	}

	private HttpResponse<String> socialLogin(String name, String channel, String proof) throws Exception {
		return send("POST", ROOT + name + "/login", Map.of("client", channel, "providerProof", proof), null, origin(channel));
	}

	private HttpResponse<String> link(String name, String token, String proof, String fresh) throws Exception {
		return send("PUT", IDENTITIES + name, Map.of("providerProof", proof, "reauthenticationToken", fresh), token, Map.of());
	}

	private String reauthenticate(String token, String purpose, String method, String value) throws Exception {
		return read(send("POST", REAUTH, Map.of("purpose", purpose, method, value), token, Map.of()), 200)
				.path("reauthenticationToken").asText();
	}

	private String passwordLogin(String email) throws Exception {
		return read(send("POST", "/v1/auth/login", Map.of("client", "MOBILE", "email", email, "password", PASSWORD),
				null, Map.of()), 200).path("sessionToken").asText();
	}

	private UUID emailAccount(String email, boolean verified) {
		var id = UUID.randomUUID();
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, email, verified ? now : null, passwords.encode(PASSWORD), now);
		return id;
	}

	private int countLinks(UUID account) {
		return jdbc.queryForObject("select count(*) from buddyup.account_login_identity where account_id = ?", Integer.class, account);
	}

	private List<HttpResponse<String>> concurrently(Callable<HttpResponse<String>> first, Callable<HttpResponse<String>> second) throws Exception {
		var start = new CountDownLatch(1);
		try (var callers = Executors.newFixedThreadPool(2)) {
			var left = callers.submit(() -> {
				start.await();
				return first.call();
			});
			var right = callers.submit(() -> {
				start.await();
				return second.call();
			});
			start.countDown();
			return List.of(left.get(20, TimeUnit.SECONDS), right.get(20, TimeUnit.SECONDS));
		}
	}

	private void problem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
	}

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private HttpResponse<String> send(String method, String path, Object body, String token, Map<String, String> headers) throws Exception {
		var builder = request(path);
		headers.forEach(builder::header);
		if (token != null) builder.header("Authorization", "Bearer " + token);
		if (body != null) builder.header("Content-Type", "application/json");
		var payload = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
		return http.send(builder.method(method, payload).build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest.Builder request(String path) {
		return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(20));
	}

	private static Map<String, String> origin(String channel) {
		return channel.equals("WEB") ? Map.of("Origin", ORIGIN) : Map.of();
	}

	private static Map<String, String> reauthHeader(String token) {
		return Map.of("X-Reauthentication-Token", token);
	}

	private static String subject() {
		return UUID.randomUUID().toString();
	}

	private static String address(String domain) {
		return subject() + "@" + domain;
	}

	private static Map<String, String> parameters(String raw) {
		var fields = new HashMap<String, String>();
		for (String pair : raw.split("&")) {
			var parts = pair.split("=", 2);
			fields.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
		}
		return fields;
	}

	private record Flow(String provider, String id, String state, String nonce, String verifier) {}

	@TestConfiguration(proxyBeanMethods = false)
	static class ProvidersConfiguration {
		@Bean
		@Primary
		TestClock socialClock() {
			return new TestClock(START);
		}

		@Bean(destroyMethod = "close")
		ProviderStub providerStub(TestClock clock) throws Exception {
			return new ProviderStub(clock);
		}

		@Bean
		@Primary
		SocialProviderEndpoints testEndpoints(ProviderStub stub) {
			return new SocialProviderEndpoints(stub.endpoints("google"), stub.endpoints("apple"));
		}
	}

	static class ProviderStub implements AutoCloseable {
		private final TestClock clock;
		private final HttpServer server;
		private final RSAKey signingKey;
		private final RSAKey untrustedKey;
		private final Map<String, ProviderResponse> tokens = new ConcurrentHashMap<>();

		ProviderStub(TestClock clock) throws IOException, JOSEException {
			this.clock = clock;
			signingKey = new RSAKeyGenerator(2048).keyID("provider-test-key").generate();
			untrustedKey = new RSAKeyGenerator(2048).generate();
			server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/keys", exchange -> json(exchange, 200, new JWKSet(signingKey.toPublicJWK()).toString()));
			server.createContext("/token", this::token);
			server.start();
		}

		SocialProviderEndpoints.Endpoints endpoints(String name) {
			String local = "http://127.0.0.1:" + server.getAddress().getPort();
			return new SocialProviderEndpoints.Endpoints("https://" + name + ".example.test/authorize", local + "/token", local + "/keys");
		}

		void respond(Flow flow, String code, String subject, String email, String nonce, String audience, Instant expiry) throws JOSEException {
			respond(flow, code, subject, email, nonce, audience, expiry, signingKey);
		}

		void respondWithUntrustedSignature(Flow flow, String code) throws JOSEException {
			respond(flow, code, subject(), address("gmail.com"), flow.nonce(), "google-test-client",
					clock.instant().plusSeconds(180), untrustedKey);
		}

		private void respond(Flow flow, String code, String subject, String email, String nonce, String audience,
				Instant expiry, RSAKey privateKey) throws JOSEException {
			var claims = new JWTClaimsSet.Builder().issuer(flow.provider().equals("google") ? "https://accounts.google.com" : "https://appleid.apple.com")
					.subject(subject).audience(audience).issueTime(Date.from(clock.instant())).expirationTime(Date.from(expiry)).claim("nonce", nonce);
			if (email != null) claims.claim("email", email).claim("email_verified", flow.provider().equals("google") ? true : "true");
			var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(), claims.build());
			jwt.sign(new RSASSASigner(privateKey));
			tokens.put(code, new ProviderResponse(flow, jwt.serialize()));
		}

		private void token(HttpExchange exchange) throws IOException {
			var params = parameters(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			var selected = tokens.remove(params.getOrDefault("code", ""));
			if (selected == null || !"POST".equals(exchange.getRequestMethod()) || !matches(selected.flow(), params)) {
				json(exchange, 400, "{\"error\":\"invalid_grant\"}");
				return;
			}
			json(exchange, 200, "{\"id_token\":\"" + selected.token() + "\"}");
		}

		private boolean matches(Flow flow, Map<String, String> params) {
			return (flow.provider() + "-test-client").equals(params.get("client_id"))
					&& (flow.provider() + "-test-secret").equals(params.get("client_secret"))
					&& (ORIGIN + ROOT + flow.provider() + "/callback").equals(params.get("redirect_uri"))
					&& "authorization_code".equals(params.get("grant_type"))
					&& (flow.provider().equals("google") ? flow.verifier().equals(params.get("code_verifier")) : !params.containsKey("code_verifier"));
		}

		private void json(HttpExchange exchange, int status, String body) throws IOException {
			try (exchange) {
				byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(status, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		}

		@Override
		public void close() {
			server.stop(0);
		}

		private record ProviderResponse(Flow flow, String token) {}
	}
}
