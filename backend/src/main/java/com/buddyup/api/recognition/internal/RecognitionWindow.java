package com.buddyup.api.recognition.internal;

import java.time.Duration;
import java.time.OffsetDateTime;

import com.buddyup.api.matchmaking.MatchmakingConnections.Connection;

final class RecognitionWindow {
	private static final Duration WINDOW = Duration.ofDays(7);
	private static final Duration REMINDER_DELAY = Duration.ofHours(24);

	private RecognitionWindow() {}

	static OffsetDateTime expiresAt(OffsetDateTime acceptedAt) {
		return acceptedAt.plus(WINDOW);
	}

	static OffsetDateTime remindsAt(OffsetDateTime acceptedAt) {
		return acceptedAt.plus(REMINDER_DELAY);
	}

	static boolean isOpen(Connection connection, OffsetDateTime now) {
		return connection.accepted() && connection.acceptedAt() != null
				&& !connection.initiatorId().equals(connection.recipientId())
				&& !now.isBefore(connection.acceptedAt()) && now.isBefore(expiresAt(connection.acceptedAt()));
	}

	static boolean isReminderDue(Connection connection, OffsetDateTime now) {
		return isOpen(connection, now) && !now.isBefore(remindsAt(connection.acceptedAt()));
	}
}
