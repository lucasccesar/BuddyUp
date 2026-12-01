package com.buddyup.api.notifications.internal;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class ExpoPushClient {
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
	private final ObjectMapper json;
	private final URI send;
	private final URI receipts;
	private final String accessToken;

	ExpoPushClient(ObjectMapper json,
			@Value("${buddyup.notifications.expo-base-url:https://exp.host/--/api/v2/push/}") URI base,
			@Value("${buddyup.notifications.expo-access-token:}") String accessToken) {
		this.json = json;
		this.send = base.resolve("send");
		this.receipts = base.resolve("getReceipts");
		this.accessToken = accessToken;
	}

	PushResult send(String deviceToken, UUID noticeId, String title, String body, OffsetDateTime deadline)
			throws IOException, InterruptedException {
		var response = post(send, Map.of("to", deviceToken, "title", title, "body", body,
				"expiration", deadline.toEpochSecond(), "data", Map.of("notificationId", noticeId)));
		if (response == null) return PushResult.failed();
		var ticket = response.path("data");
		if (ticket.isArray()) ticket = ticket.path(0);
		if ("ok".equals(ticket.path("status").asText()) && !ticket.path("id").asText().isBlank()) {
			return new PushResult(ticket.path("id").asText(), PushState.TICKETED, false);
		}
		return error(ticket, true);
	}

	PushResult receipt(String ticketId) throws IOException, InterruptedException {
		var response = post(receipts, Map.of("ids", List.of(ticketId)));
		if (response == null) return PushResult.failed();
		var receipt = response.path("data").path(ticketId);
		if ("ok".equals(receipt.path("status").asText())) return new PushResult(null, PushState.DELIVERED, false);
		return error(receipt, false);
	}

	private PushResult error(JsonNode entry, boolean retryRateLimit) throws IOException {
		if (!"error".equals(entry.path("status").asText())) throw new IOException("Push result unavailable");
		String code = entry.path("details").path("error").asText();
		if (retryRateLimit && "MessageRateExceeded".equals(code)) throw new IOException("Push rate limited");
		return new PushResult(null, PushState.FAILED, "DeviceNotRegistered".equals(code));
	}

	private JsonNode post(URI destination, Object payload) throws IOException, InterruptedException {
		var request = HttpRequest.newBuilder(destination).timeout(Duration.ofSeconds(8))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
		if (!accessToken.isBlank()) request.header("Authorization", "Bearer " + accessToken);
		var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
		int status = response.statusCode();
		if (status == 429 || status >= 500) throw new IOException("Push service temporarily unavailable");
		return status == 200 ? json.readTree(response.body()) : null;
	}

	@PreDestroy
	void close() {
		http.close();
	}
}

record PushResult(String ticketId, PushState state, boolean unregistered) {
	static PushResult failed() { return new PushResult(null, PushState.FAILED, false); }
}
