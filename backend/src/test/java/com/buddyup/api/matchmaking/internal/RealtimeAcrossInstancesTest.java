package com.buddyup.api.matchmaking.internal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.micrometer.core.instrument.MeterRegistry;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.BuddyUpApplication;
import com.buddyup.api.matchmaking.internal.RealtimeTransportTrial.Kind;
import com.buddyup.api.testing.PostgresTestContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RealtimeAcrossInstancesTest {
	private static final String PASSWORD = "test-only-realtime-password";
	private static final String ORIGIN = "https://buddyup.example.test";
	private static final String SOURCE = "realtime-transport-trial";
	private static final String ACCEPT = "text/event-stream, application/problem+json";

	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	private final HttpClient http = HttpClient.newHttpClient();
	private ConfigurableApplicationContext first;
	private ConfigurableApplicationContext second;
	private JdbcTemplate jdbc;
	private ObjectMapper json;
	private UUID game;
	private UUID mode;

	@BeforeAll
	void startInstances() {
		first = startInstance();
		second = startInstance();
		assertThat(port(first)).isNotEqualTo(port(second));
		assertThat(first.getBean(RealtimeTransportTrial.class)).isNotSameAs(second.getBean(RealtimeTransportTrial.class));
		first.getBean(RealtimeTransportTrial.class).createTrialTables();
		jdbc = first.getBean(JdbcTemplate.class);
		json = first.getBean(ObjectMapper.class);
		var rawGame = UUID.randomUUID();
		var rawMode = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active)
				values (?,?,'Realtime Tester','realtime-tester',true)
				""", SOURCE, rawGame);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,'Casual','casual',5,false,false,true)
				""", SOURCE, rawMode, rawGame);
		game = publicId("games", rawGame);
		mode = publicId("game_modes", rawMode);
	}

	@AfterAll
	void closeInstances() {
		try {
			if (second != null) second.close();
		} finally {
			if (first != null) first.close();
			http.close();
		}
	}

	@Test
	@DisplayName("[subscribe] Should Deliver And Replay Updates - When Clients Switch Between Backend Instances")
	void shouldDeliverAndReplayUpdatesWhenClientsSwitchBetweenBackendInstances() throws Exception {
		var encounter = encounter();
		var viewer = signIn(encounter.applicant().email(), "WEB");
		assertDeliveryAndReplay(encounter.publication(), encounter.owner().headers(), viewer);
		assertDeliveryAndReplay(encounter.interaction(), encounter.owner().headers(), encounter.applicant().headers());
		var availability = read(send(first, "POST", "/v1/availabilities", encounter.applicant().headers(),
				Map.of("kind", "SPOT_PLAYER", "gameIds", List.of(game))), 201).path("items").get(0);
		var invitation = read(send(first, "POST", "/v1/invitations", encounter.owner().headers(),
				Map.of("kind", "SPOT", "gameId", game, "availabilityId", uuid(availability))), 201);
		assertDeliveryAndReplay(new Topic(Kind.INTERACTION, uuid(invitation)), encounter.owner().headers(),
				encounter.applicant().headers());
	}

	@Test
	@DisplayName("[subscribe] Should Reject Private Subscriptions And Stop Delivery - When Access Is Missing Or Revoked")
	void shouldRejectPrivateSubscriptionsAndStopDeliveryWhenAccessIsMissingOrRevoked() throws Exception {
		var encounter = encounter();
		var stranger = player();
		assertProblem(events(second, encounter.interaction(), Map.of(), null), 401, "SESSION_REQUIRED");
		assertProblem(events(second, encounter.interaction(), stranger.headers(), null), 404, "INTERACTION_NOT_FOUND");
		jdbc.update("insert into buddyup.account_block (blocker_id,blocked_id,created_at) values (?,?,now())",
				encounter.owner().id(), stranger.id());
		assertProblem(events(second, encounter.publication(), stranger.headers(), null), 404, "PUBLICATION_NOT_FOUND");
		try (var open = subscribe(second, encounter.interaction(), encounter.applicant().headers(), null)) {
			assertFrame(open.read(), "ready", encounter.interaction(), 0);
			assertThat(send(first, "DELETE", "/v1/auth/session", encounter.applicant().headers(), null).statusCode()).isEqualTo(204);
			append(first, encounter.interaction(), encounter.owner().headers());
			assertThat(open.read()).isNull();
		}
	}

	@Test
	@DisplayName("[subscribe] Should Require A Fresh Snapshot - When The Requested Cursor Is Outside Retention")
	void shouldRequireAFreshSnapshotWhenTheRequestedCursorIsOutsideRetention() throws Exception {
		var encounter = encounter();
		var publication = encounter.publication();
		append(first, publication, encounter.owner().headers());
		append(second, publication, encounter.owner().headers());
		String wrongTopic = encounter.interaction().cursor(0);
		assertProblem(events(second, publication, encounter.applicant().headers(), wrongTopic), 400, "VALIDATION_FAILED");
		jdbc.update("delete from buddyup.realtime_trial_event where kind = ? and resource_id = ? and cursor_id = 1",
				publication.kind().name(), publication.id());
		assertProblem(events(second, publication, encounter.applicant().headers(), publication.cursor(0)), 409, "REPLAY_REQUIRED");
		try (var fresh = subscribe(second, publication, encounter.applicant().headers(), null)) {
			assertFrame(fresh.read(), "ready", publication, 2);
		}
	}

	@Test
	@DisplayName("[open] Should Deliver And Replay Chat Messages And Read Receipts - When Switching Instances")
	void shouldDeliverAndReplayChatMessagesAndReadReceiptsWhenSwitchingInstances() throws Exception {
		var encounter = encounter();
		var interaction = encounter.interaction().id();
		String chat = "/v1/chats/" + interaction;
		var viewer = signIn(encounter.applicant().email(), "WEB");
		var before = jdbc.queryForObject("""
				update buddyup.account_session set last_seen_at = now() - interval '10 minutes'
				where account_id = ? and channel = 'WEB' returning last_seen_at
				""", OffsetDateTime.class, encounter.applicant().id());
		String last;
		try (var open = subscribe(chatEvents(second, chat, viewer, null))) {
			assertChatFrame(open.read(), "ready", interaction, 0);
			var sent = read(send(first, "POST", chat + "/messages", encounter.owner().headers(),
					Map.of("id", UUID.randomUUID(), "text", "First message")), 201);
			var live = open.read();
			assertChatFrame(live, "resource.changed", interaction, 1);
			last = live.id();
			read(send(first, "PATCH", chat + "/messages/" + uuid(sent), encounter.owner().headers(),
					Map.of("text", "Edited message")), 200);
		}
		var reply = read(send(second, "POST", chat + "/messages", encounter.applicant().headers(),
				Map.of("id", UUID.randomUUID(), "text", "Second message")), 201);
		String readStatus = chat + "/read-status";
		assertThat(send(second, "PUT", readStatus, encounter.owner().headers(), Map.of("messageId", uuid(reply))).statusCode())
				.isEqualTo(204);
		try (var resumed = subscribe(chatEvents(first, chat, viewer, last))) {
			assertChatFrame(resumed.read(), "ready", interaction, 1);
			assertChatFrame(resumed.read(), "resource.changed", interaction, 2);
			assertChatFrame(resumed.read(), "resource.changed", interaction, 3);
			assertChatFrame(resumed.read(), "resource.changed", interaction, 4);
		}
		assertThat(jdbc.queryForObject("""
				select last_seen_at from buddyup.account_session where account_id = ? and channel = 'WEB'
				""", OffsetDateTime.class, encounter.applicant().id())).isEqualTo(before);
		assertThat(read(send(first, "GET", readStatus, viewer, null), 200).path("peerReadThrough").asLong())
				.isEqualTo(reply.path("position").asLong());
	}

	@Test
	@DisplayName("[open] Should Reject Unknown And Expired Chat Cursors And End Revoked Streams - When Access Changes")
	void shouldRejectUnknownAndExpiredChatCursorsAndEndRevokedStreamsWhenAccessChanges() throws Exception {
		var encounter = encounter();
		var interaction = encounter.interaction().id();
		String chat = "/v1/chats/" + interaction;
		var viewer = encounter.applicant().headers();
		var meters = second.getBean(MeterRegistry.class);
		var opening = meters.get("buddyup.chat.stream.open").timer();
		long previousOpenings = opening.count();
		assertProblem(http.send(chatEvents(second, chat, Map.of(), null), HttpResponse.BodyHandlers.ofString()),
				401, "SESSION_REQUIRED");
		assertProblem(http.send(chatEvents(second, chat, player().headers(), null), HttpResponse.BodyHandlers.ofString()),
				404, "CHAT_NOT_FOUND");
		assertProblem(http.send(chatEvents(second, chat, viewer, "chat:" + UUID.randomUUID() + ":0"),
				HttpResponse.BodyHandlers.ofString()), 400, "INVALID_REQUEST");
		read(send(first, "POST", chat + "/messages", encounter.owner().headers(),
				Map.of("id", UUID.randomUUID(), "text", "Old event")), 201);
		jdbc.update("update buddyup.chat_change set occurred_at = now() - interval '2 hours' where interaction_id = ?", interaction);
		assertProblem(http.send(chatEvents(second, chat, viewer, "chat:" + interaction + ":0"),
				HttpResponse.BodyHandlers.ofString()), 409, "REPLAY_REQUIRED");
		try (var open = subscribe(chatEvents(second, chat, viewer, null))) {
			assertChatFrame(open.read(), "ready", interaction, 1);
			assertThat(opening.count()).isEqualTo(previousOpenings + 1);
			assertThat(meters.get("buddyup.chat.streams.active").gauge().value()).isGreaterThanOrEqualTo(1);
			assertThat(send(first, "DELETE", "/v1/auth/session", viewer, null).statusCode()).isEqualTo(204);
			assertThat(open.read()).isNull();
		}
	}

	private void assertDeliveryAndReplay(Topic topic, Map<String, String> writer, Map<String, String> viewer) throws Exception {
		String lastSeen;
		try (var stream = subscribe(second, topic, viewer, null)) {
			assertFrame(stream.read(), "ready", topic, 0);
			append(first, topic, writer);
			var live = stream.read();
			assertFrame(live, "resource.changed", topic, 1);
			lastSeen = live.id();
		}
		append(first, topic, writer);
		append(second, topic, writer);
		try (var resumed = subscribe(first, topic, viewer, lastSeen)) {
			assertFrame(resumed.read(), "ready", topic, 1);
			assertFrame(resumed.read(), "resource.changed", topic, 2);
			assertFrame(resumed.read(), "resource.changed", topic, 3);
			append(second, topic, writer);
			assertFrame(resumed.read(), "resource.changed", topic, 4);
		}
	}

	private ConfigurableApplicationContext startInstance() {
		return new SpringApplicationBuilder(BuddyUpApplication.class)
				.profiles("realtime-transport-trial")
				.run("--server.port=0", "--server.address=127.0.0.1",
						"--spring.datasource.url=" + postgres.getJdbcUrl(), "--spring.datasource.username=" + postgres.getUsername(),
						"--spring.datasource.password=" + postgres.getPassword(), "--spring.datasource.hikari.maximum-pool-size=4",
						"--buddyup.registration.code-key=test-only-transport-key-0123456789", "--buddyup.accounts.web-origin=" + ORIGIN);
	}

	private int port(ConfigurableApplicationContext instance) {
		return instance.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
	}

	private UUID publicId(String name, UUID raw) {
		return jdbc.queryForObject("select md5(jsonb_build_array(?::text, ?::text, ?::uuid)::text)::uuid",
				UUID.class, name, SOURCE, raw);
	}

	private Player player() throws Exception {
		var id = UUID.randomUUID();
		String email = id + "@example.test";
		String hash = first.getBean(PasswordEncoder.class).encode(PASSWORD);
		jdbc.update("""
				insert into buddyup.account (id,email_normalized,email_verified_at,password_hash,state,created_at)
				values (?,?,now(),?,'ACTIVE',now())
				""", id, email, hash);
		jdbc.update("""
				insert into buddyup.player_profile (account_id,display_name,nickname,nickname_key,country_or_region_code)
				values (?,'Realtime Tester',?,?,'BR')
				""", id, id.toString(), id.toString());
		return new Player(id, email, signIn(email, "MOBILE"));
	}

	private Map<String, String> signIn(String email, String client) throws Exception {
		boolean web = "WEB".equals(client);
		var result = send(first, "POST", "/v1/auth/login", web ? Map.of("Origin", ORIGIN) : Map.of(),
				Map.of("client", client, "email", email, "password", PASSWORD));
		var session = read(result, 200);
		return web ? Map.of("Cookie", result.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0])
				: Map.of("Authorization", "Bearer " + session.path("sessionToken").asText());
	}

	private Encounter encounter() throws Exception {
		var owner = player();
		var applicant = player();
		var posting = read(send(first, "POST", "/v1/publications", owner.headers(), Map.of("kind", "SPOT_GROUP",
				"gameId", game, "modeId", mode, "positions", List.of(Map.of("quantity", 1)))), 201);
		var publication = new Topic(Kind.PUBLICATION, uuid(posting));
		var application = read(send(first, "POST", "/v1/publications/" + publication.id() + "/applications", applicant.headers(),
				Map.of("positionIds", List.of(uuid(posting.path("positions").get(0))))), 201);
		return new Encounter(publication, new Topic(Kind.INTERACTION, uuid(application)), owner, applicant);
	}

	private UUID uuid(JsonNode value) {
		return UUID.fromString(value.path("id").asText());
	}

	private void assertFrame(Frame frame, String type, Topic topic, long sequence) {
		assertThat(frame).isNotNull();
		assertThat(frame.event()).isEqualTo(type);
		assertThat(frame.id()).isEqualTo(topic.cursor(sequence));
		assertThat(json.readTree(frame.data()).path("resourceId").asText()).isEqualTo(topic.id().toString());
	}

	private void append(ConfigurableApplicationContext instance, Topic topic, Map<String, String> headers) throws Exception {
		var response = send(instance, "POST", topic.path() + "/changes", headers, null);
		assertThat(response.statusCode()).as(response.body()).isEqualTo(204);
	}

	private Stream subscribe(ConfigurableApplicationContext instance, Topic topic, Map<String, String> headers, String last)
			throws Exception {
		return subscribe(eventRequest(instance, topic, headers, last));
	}

	private Stream subscribe(HttpRequest request) throws Exception {
		var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
		try {
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/event-stream");
			return new Stream(new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8)));
		} catch (AssertionError failure) {
			response.body().close();
			throw failure;
		}
	}

	private HttpRequest chatEvents(ConfigurableApplicationContext instance, String chat, Map<String, String> headers,
			String last) {
		var request = request(instance, chat + "/events", headers).header("Accept", "text/event-stream");
		if (last != null) request.header("Last-Event-ID", last);
		return request.GET().build();
	}

	private void assertChatFrame(Frame frame, String type, UUID interaction, long position) {
		assertThat(frame).isNotNull();
		assertThat(frame.event()).isEqualTo(type);
		assertThat(frame.id()).isEqualTo("chat:" + interaction + ":" + position);
		assertThat(json.readTree(frame.data())).isEqualTo(json.valueToTree(Map.of("resourceId", interaction)));
	}

	private HttpResponse<String> events(ConfigurableApplicationContext instance, Topic topic, Map<String, String> headers,
			String last) throws Exception {
		return http.send(eventRequest(instance, topic, headers, last), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest eventRequest(ConfigurableApplicationContext instance, Topic topic, Map<String, String> headers, String last) {
		var request = request(instance, topic.path() + "/events", headers).header("Accept", ACCEPT);
		if (last != null) request.header("Last-Event-ID", last);
		return request.GET().build();
	}

	private HttpResponse<String> send(ConfigurableApplicationContext instance, String method, String path, Map<String, String> headers,
			Object payload) throws Exception {
		var request = request(instance, path, headers);
		if (payload != null) request.header("Content-Type", "application/json");
		var body = payload == null ? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload));
		return http.send(request.method(method, body).build(), HttpResponse.BodyHandlers.ofString());
	}

	private HttpRequest.Builder request(ConfigurableApplicationContext instance, String path, Map<String, String> headers) {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port(instance) + path)).timeout(Duration.ofSeconds(20));
		headers.forEach(request::header);
		return request;
	}

	private JsonNode read(HttpResponse<String> response, int status) {
		assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
		return json.readTree(response.body());
	}

	private void assertProblem(HttpResponse<String> response, int status, String code) {
		assertThat(read(response, status).path("code").asText()).isEqualTo(code);
	}

	private record Topic(Kind kind, UUID id) {
		String path() { return "/_test/realtime/" + kind + "/" + id; }
		String cursor(long sequence) { return kind + ":" + id + ":" + sequence; }
	}

	private record Player(UUID id, String email, Map<String, String> headers) {}
	private record Encounter(Topic publication, Topic interaction, Player owner, Player applicant) {}
	private record Frame(String id, String event, String data) {}

	private record Stream(BufferedReader reader) implements AutoCloseable {
		Frame read() throws IOException {
			String id = null;
			String event = null;
			String data = null;
			for (String line; (line = reader.readLine()) != null;) {
				if (line.isEmpty() && data != null) return new Frame(id, event, data);
				if (line.startsWith("id:")) id = value(line);
				if (line.startsWith("event:")) event = value(line);
				if (line.startsWith("data:")) data = value(line);
			}
			return null;
		}

		private String value(String line) {
			String value = line.substring(line.indexOf(':') + 1);
			return value.startsWith(" ") ? value.substring(1) : value;
		}

		@Override
		public void close() throws IOException {
			reader.close();
		}
	}
}
