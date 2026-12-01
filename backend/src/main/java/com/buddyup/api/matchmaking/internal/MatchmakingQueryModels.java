package com.buddyup.api.matchmaking.internal;

import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

enum DiscoveryKind { SPOT_GROUP, SPOT_PLAYER, RECURRING_RECRUITMENT, RECURRING_PLAYER }

record DiscoveryItem(UUID id, DiscoveryKind kind, UUID playerId, UUID gameId, UUID modeId,
		OffsetDateTime createdAt, OffsetDateTime expiresAt) {}

record HomeSummary(List<HomeGameSummary> games) {}

record HomeGameSummary(UUID gameId, long spotGroups, long spotPlayers, long recurringRecruitments, long recurringPlayers) {}

record MatchmakingActivity(UUID id, String kind, String status, String closeReason, UUID gameId, OffsetDateTime createdAt,
		OffsetDateTime expiresAt, OffsetDateTime finishedAt) {
	OffsetDateTime activityAt() {
		return finishedAt == null ? createdAt : finishedAt;
	}
}

record MatchmakingPage<T>(List<T> items, String nextCursor) {}

record MatchmakingCursor(OffsetDateTime time, String kind, UUID id) {
	static MatchmakingCursor parse(String encoded) {
		if (encoded == null) return null;
		if (encoded.length() > 180) throw PublicationFailure.invalid();
		try {
			var decoded = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
			var parts = decoded.split("\\|", -1);
			if (parts.length != 3 || !parts[1].matches("[A-Z_]{1,24}")) throw new IllegalArgumentException();
			return new MatchmakingCursor(OffsetDateTime.parse(parts[0]), parts[1], UUID.fromString(parts[2]));
		} catch (DateTimeException | IllegalArgumentException invalid) {
			throw PublicationFailure.invalid();
		}
	}

	String encode() {
		var value = time + "|" + kind + "|" + id;
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
	}
}
