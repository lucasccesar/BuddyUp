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

import com.buddyup.api.accounts.StaffAuthorization;
import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
		"buddyup.registration.code-key=test-only-registration-key-0123456789",
		"buddyup.accounts.web-origin=https://buddyup.example.test"})
class StaffRoleHttpTest {
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String PASSWORD = "staff-role-test-password";
	private static final String UNRECOGNIZED_PROOF = "A".repeat(43);
	private static final Instant START = Instant.parse("2026-11-30T15:00:00Z");

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort int port;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired PasswordEncoder passwords;
	@Autowired StaffAuthorization permissions;
	@Autowired TestClock clock;

	private final HttpClient http = HttpClient.newHttpClient();
	private UUID owner;
	private UUID target;
	private Map<String, String> ownerSession;

	@BeforeEach
	void seed() throws Exception {
		clock.setInstant(START);
		owner = account(StaffRole.OWNER);
		target = account();
		ownerSession = webSession(owner);
	}

	@Test
	@DisplayName("[replaceAccountRoles] Should Grant And Revoke Cumulative Roles With Audit - When The Owner Confirms Access")
	void shouldGrantAndRevokeCumulativeRolesWithAuditWhenOwnerConfirmsAccess() throws Exception {
		String nativeToken = read(send("POST", "/v1/auth/login", login(target, "MOBILE"), Map.of()), 200)
				.path("sessionToken").asText();
		var nativeSession = Map.of("Authorization", "Bearer " + nativeToken);
		assertThat(sessionRoles(nativeSession)).isEmpty();
		permissions.requirePermission(owner, StaffRole.CATALOG);
		permissions.requirePermission(owner, StaffRole.MODERATION);

		var grant = change(List.of("MODERATION", "CATALOG"), "Assign operational roles", proof(ownerSession));
		assertThat(send("PUT", path(target), grant, ownerSession).statusCode()).isEqualTo(204);
		assertThat(sessionRoles(nativeSession)).containsExactly("CATALOG", "MODERATION");
		permissions.requirePermission(target, StaffRole.CATALOG);
		permissions.requirePermission(target, StaffRole.MODERATION);
		assertThatThrownBy(() -> permissions.requirePermission(target, StaffRole.OWNER))
				.isInstanceOf(RegistrationFailure.class).hasMessage("ROLE_FORBIDDEN");
		assertAudit("Assign operational roles", List.of(), List.of("CATALOG", "MODERATION"));

		var revoke = change(List.of(), "End staff access", proof(ownerSession));
		assertThat(send("PUT", path(target), revoke, ownerSession).statusCode()).isEqualTo(204);
		assertThat(sessionRoles(nativeSession)).isEmpty();
		assertThatThrownBy(() -> permissions.requirePermission(target, StaffRole.CATALOG))
				.isInstanceOf(RegistrationFailure.class).hasMessage("ROLE_FORBIDDEN");
		assertAudit("End staff access", List.of("CATALOG", "MODERATION"), List.of());
	}

	@Test
	@DisplayName("[replaceAccountRoles] Should Deny Management - When The Actor Lacks The Owner Role")
	void shouldDenyManagementWhenActorLacksOwnerRole() throws Exception {
		for (UUID actor : List.of(account(), account(StaffRole.CATALOG), account(StaffRole.MODERATION))) {
			var session = webSession(actor);
			assertProblem(send("POST", "/v1/auth/reauthentications", reauthentication("CHANGE_ROLES"), session),
					403, "ROLE_FORBIDDEN");
			assertProblem(send("PUT", path(target), change(List.of("OWNER"), "Escalate roles", UNRECOGNIZED_PROOF), session),
					403, "ROLE_FORBIDDEN");
		}
		assertThat(auditCount()).isZero();
		assertThat(sessionRoles(webSession(target))).isEmpty();
	}

	@Test
	@DisplayName("[replaceAccountRoles] Should Reject The Request - When Authentication Or Web Proof Is Missing")
	void shouldRejectRequestWhenAuthenticationOrWebProofIsMissing() throws Exception {
		var body = change(List.of("CATALOG"), "Assign catalog", UNRECOGNIZED_PROOF);
		assertProblem(send("PUT", path(target), body, Map.of()), 401, "SESSION_REQUIRED");
		var noCsrf = Map.of("Cookie", ownerSession.get("Cookie"), "Origin", ORIGIN);
		assertProblem(send("PUT", path(target), body, noCsrf), 403, "CSRF_INVALID");
		String token = read(send("POST", "/v1/auth/login", login(owner, "MOBILE"), Map.of()), 200)
				.path("sessionToken").asText();
		assertProblem(send("PUT", path(target), body, Map.of("Authorization", "Bearer " + token)), 403, "ROLE_FORBIDDEN");
		assertThat(auditCount()).isZero();
	}

	@Test
	@DisplayName("[replaceAccountRoles] Should Reject Reauthentication - When Purpose, Session Or Deadline Is Invalid")
	void shouldRejectReauthenticationWhenPurposeSessionOrDeadlineIsInvalid() throws Exception {
		String roleProof = proof(ownerSession);
		String emailProof = read(send("POST", "/v1/auth/reauthentications", reauthentication("CHANGE_EMAIL"), ownerSession),
				200).path("reauthenticationToken").asText();
		var roleChange = change(List.of("MODERATION"), "Assign review duties", roleProof);
		assertProblem(send("PUT", path(target), roleChange, webSession(owner)), 403, "REAUTHENTICATION_REQUIRED");
		assertProblem(send("PUT", path(target), change(List.of("CATALOG"), "Assign catalog", emailProof), ownerSession),
				403, "REAUTHENTICATION_REQUIRED");
		clock.setInstant(START.plus(Duration.ofMinutes(5)));
		assertProblem(send("PUT", path(target), roleChange, ownerSession), 403, "REAUTHENTICATION_REQUIRED");
		assertThat(auditCount()).isZero();
	}

	@Test
	@DisplayName("[replaceAccountRoles] Should Invalidate Prior Proof - When The Owner Role Is Revoked And Restored")
	void shouldInvalidatePriorProofWhenOwnerRoleIsRevokedAndRestored() throws Exception {
		UUID delegate = account(StaffRole.OWNER);
		var delegateSession = webSession(delegate);
		String previousProof = proof(delegateSession);
		var removeOwner = change(List.of("CATALOG"), "Remove administration", proof(ownerSession));
		assertThat(send("PUT", path(delegate), removeOwner, ownerSession).statusCode()).isEqualTo(204);
		assertThat(sessionRoles(delegateSession)).containsExactly("CATALOG");
		var changeByDelegate = change(List.of("MODERATION"), "Assign review duties", previousProof);
		assertProblem(send("PUT", path(target), changeByDelegate, delegateSession), 403, "ROLE_FORBIDDEN");

		var restoreOwner = change(List.of("OWNER"), "Restore administration", proof(ownerSession));
		assertThat(send("PUT", path(delegate), restoreOwner, ownerSession).statusCode()).isEqualTo(204);
		assertProblem(send("PUT", path(target), changeByDelegate, delegateSession), 403, "REAUTHENTICATION_REQUIRED");
		assertThat(auditCount()).isZero();
	}

	@Test
	@DisplayName("[replaceAccountRoles] Should Preserve Roles And Proof - When Validation Or Audit Fails")
	void shouldPreserveRolesAndProofWhenValidationOrAuditFails() throws Exception {
		String proof = proof(ownerSession);
		assertProblem(send("PUT", path(target), change(List.of("UNKNOWN"), "Invalid role", proof), ownerSession),
				400, "VALIDATION_FAILED");
		assertProblem(send("PUT", path(target), change(List.of(0), "Invalid ordinal", proof), ownerSession),
				400, "VALIDATION_FAILED");
		assertProblem(send("PUT", path(target), change(List.of("CATALOG", "CATALOG"), "Duplicate", proof), ownerSession),
				400, "VALIDATION_FAILED");
		var body = change(List.of("CATALOG"), "Assign catalog", proof);
		assertProblem(send("PUT", path(UUID.randomUUID()), body, ownerSession), 404, "ACCOUNT_NOT_FOUND");
		jdbc.execute("alter table buddyup.staff_role_audit add constraint test_reject_audit check (reason <> 'Assign catalog')");
		try {
			assertProblem(send("PUT", path(target), body, ownerSession), 500, "INTERNAL_ERROR");
			assertThat(sessionRoles(webSession(target))).isEmpty();
			assertThat(auditCount()).isZero();
		} finally {
			jdbc.execute("alter table buddyup.staff_role_audit drop constraint test_reject_audit");
		}
		assertThat(send("PUT", path(target), body, ownerSession).statusCode()).isEqualTo(204);
		assertThat(auditCount()).isEqualTo(1);
	}

	@Test
	@DisplayName("[replaceAccountRoles] Should Audit A Single Change - When Two Requests Use The Same Proof")
	void shouldAuditSingleChangeWhenTwoRequestsUseSameProof() throws Exception {
		var body = change(List.of("OWNER"), "Grant administration", proof(ownerSession));
		var request = request("PUT", path(target), body, ownerSession);
		var first = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
		var second = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
		var firstResult = first.get(20, TimeUnit.SECONDS);
		var secondResult = second.get(20, TimeUnit.SECONDS);
		assertThat(List.of(firstResult.statusCode(), secondResult.statusCode())).containsExactlyInAnyOrder(204, 403);
		assertProblem(firstResult.statusCode() == 403 ? firstResult : secondResult, 403, "REAUTHENTICATION_REQUIRED");
		assertThat(auditCount()).isEqualTo(1);
		permissions.requirePermission(target, StaffRole.OWNER);
	}

	private UUID account(StaffRole... roles) {
		var id = UUID.randomUUID();
		var now = OffsetDateTime.now(clock);
		jdbc.update("""
				insert into buddyup.account (id, email_normalized, email_verified_at, password_hash, state, created_at)
				values (?, ?, ?, ?, 'ACTIVE', ?)
				""", id, id + "@example.test", now, passwords.encode(PASSWORD), now);
		for (StaffRole role : roles) jdbc.update("insert into buddyup.account_staff_role (account_id, role) values (?, ?)", id, role.name());
		return id;
	}

	private Map<String, String> webSession(UUID account) throws Exception {
		var response = send("POST", "/v1/auth/login", login(account, "WEB"), Map.of("Origin", ORIGIN));
		var session = read(response, 200).path("session");
		String cookie = response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
		return Map.of("Cookie", cookie, "Origin", ORIGIN, "X-CSRF-Token", session.path("csrfToken").asText());
	}

	private List<String> sessionRoles(Map<String, String> session) throws Exception {
		return read(send("GET", "/v1/auth/session", null, session), 200).path("roles").values().stream()
				.map(JsonNode::asText).toList();
	}

	private String proof(Map<String, String> session) throws Exception {
		return read(send("POST", "/v1/auth/reauthentications", reauthentication("CHANGE_ROLES"), session), 200)
				.path("reauthenticationToken").asText();
	}

	private void assertAudit(String reason, List<String> previous, List<String> replacement) {
		jdbc.queryForObject("""
				select actor_id, occurred_at, roles_before, roles_after from buddyup.staff_role_audit
				where target_id = ? and reason = ?
				""", (row, index) -> {
			assertThat(row.getObject("actor_id", UUID.class)).isEqualTo(owner);
			assertThat(row.getObject("occurred_at", OffsetDateTime.class).toInstant()).isEqualTo(clock.instant());
			assertThat(List.of((String[]) row.getArray("roles_before").getArray())).isEqualTo(previous);
			assertThat(List.of((String[]) row.getArray("roles_after").getArray())).isEqualTo(replacement);
			return reason;
		}, target, reason);
	}

	private int auditCount() {
		return jdbc.queryForObject("select count(*) from buddyup.staff_role_audit where target_id = ?", Integer.class, target);
	}

	private String path(UUID id) {
		return "/v1/admin/accounts/" + id + "/roles";
	}

	private Map<String, Object> change(List<?> roles, String reason, String proof) {
		return Map.of("roles", roles, "reason", reason, "reauthenticationToken", proof);
	}

	private Map<String, String> login(UUID id, String channel) {
		return Map.of("email", id + "@example.test", "password", PASSWORD, "client", channel);
	}

	private Map<String, String> reauthentication(String purpose) {
		return Map.of("purpose", purpose, "password", PASSWORD);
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
		TestClock staffClock() {
			return new TestClock(START);
		}
	}
}
