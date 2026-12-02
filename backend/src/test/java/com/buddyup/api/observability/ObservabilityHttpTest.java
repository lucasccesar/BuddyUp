package com.buddyup.api.observability;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.testing.PostgresTestContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@ActiveProfiles("observability")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
@DirtiesContext
class ObservabilityHttpTest {
	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@LocalServerPort
	int applicationPort;

	@LocalManagementPort
	int managementPort;

	@Test
	@DisplayName("[onStop] Should Export HTTP Failure Metrics And Safe Logs - When A Request Fails")
	void shouldExportHttpFailureMetricsAndSafeLogsWhenRequestFails(CapturedOutput output) throws Exception {
		try (var client = HttpClient.newHttpClient()) {
			assertThat(get(client, applicationPort, "/v1/test-failure/private-id?query=private-query").statusCode())
					.isEqualTo(503);
			assertThat(get(client, applicationPort, "/readyz").statusCode()).isEqualTo(200);
			assertThat(get(client, applicationPort, "/actuator/prometheus").statusCode()).isEqualTo(404);

			var scrape = get(client, managementPort, "/actuator/prometheus");
			assertThat(scrape.statusCode()).isEqualTo(200);
			assertThat(scrape.body().lines().filter(line -> line.startsWith("http_server_requests_seconds_bucket{")))
					.anySatisfy(line -> assertThat(line).contains("status=\"503\"", "uri=\"/v1/test-failure/{id}\""));
			assertThat(scrape.body())
					.contains("hikaricp_connections_active", "buddyup_chat_streams_active", "buddyup_tasks_queue_lag_seconds")
					.doesNotContain("private-id", "private-query");
			assertThat(output.getOut()).contains("\"event_name\":\"http_request_failed\"",
					"\"http_route\":\"/v1/test-failure/{id}\"", "\"http_status_code\":503")
					.doesNotContain("private-id", "private-query");
		}
	}

	private HttpResponse<String> get(HttpClient client, int port, String path) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.timeout(Duration.ofSeconds(10)).build();
		return client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Fixture {
		@Bean
		TestFailureController testFailureController() {
			return new TestFailureController();
		}
	}

	@RestController
	@TestComponent
	static class TestFailureController {
		@GetMapping("/v1/test-failure/{id}")
		ResponseEntity<Void> fail() {
			return ResponseEntity.status(503).build();
		}
	}
}
