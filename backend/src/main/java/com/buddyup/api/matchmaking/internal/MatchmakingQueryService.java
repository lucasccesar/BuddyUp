package com.buddyup.api.matchmaking.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

@Service
class MatchmakingQueryService {
	private static final int MAX_PAGE_SIZE = 100;
	private static final int MAX_LANGUAGES = 20;
	private static final Pattern LANGUAGE = Pattern.compile("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*");

	private final DiscoveryRepository discovery;
	private final MatchmakingActivityRepository activities;
	private final Clock clock;

	MatchmakingQueryService(DiscoveryRepository discovery, MatchmakingActivityRepository activities, Clock clock) {
		this.discovery = discovery;
		this.activities = activities;
		this.clock = clock;
	}

	HomeSummary getHomeSummary(UUID viewer) {
		return new HomeSummary(discovery.home(viewer, now()));
	}

	MatchmakingPage<DiscoveryItem> searchDiscovery(UUID viewer, DiscoveryKind kind, UUID gameId,
			String languages, String encodedCursor, int limit) {
		validateLimit(limit);
		var cursor = MatchmakingCursor.parse(encodedCursor);
		if (cursor != null && !kind.name().equals(cursor.kind())) throw PublicationFailure.invalid();
		var rows = discovery.discover(viewer, kind, gameId, languages(languages), cursor, limit + 1, now());
		if (rows.size() <= limit) return new MatchmakingPage<>(rows, null);
		var last = rows.get(limit - 1);
		return new MatchmakingPage<>(rows.subList(0, limit),
				new MatchmakingCursor(last.createdAt(), last.kind().name(), last.id()).encode());
	}

	MatchmakingPage<MatchmakingActivity> listOwnActivities(UUID viewer, String encodedCursor, int limit) {
		validateLimit(limit);
		var rows = activities.list(viewer, MatchmakingCursor.parse(encodedCursor), limit + 1, now());
		if (rows.size() <= limit) return new MatchmakingPage<>(rows, null);
		var last = rows.get(limit - 1);
		return new MatchmakingPage<>(rows.subList(0, limit),
				new MatchmakingCursor(last.activityAt(), last.kind(), last.id()).encode());
	}

	private void validateLimit(int limit) {
		if (limit < 1 || limit > MAX_PAGE_SIZE) throw PublicationFailure.invalid();
	}

	private List<String> languages(String csv) {
		if (csv == null) return List.of();
		if (csv.length() > MAX_LANGUAGES * 36 - 1) throw PublicationFailure.invalid();
		var tags = csv.split(",", -1);
		if (tags.length > MAX_LANGUAGES) throw PublicationFailure.invalid();
		return Arrays.stream(tags).map(tag -> {
			if (tag.length() > 35 || !LANGUAGE.matcher(tag).matches()) throw PublicationFailure.invalid();
			return Locale.forLanguageTag(tag).toLanguageTag();
		}).distinct().toList();
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}
}
