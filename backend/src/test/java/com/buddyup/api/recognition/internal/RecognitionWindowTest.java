package com.buddyup.api.recognition.internal;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.buddyup.api.matchmaking.MatchmakingConnections.Connection;

import static org.assertj.core.api.Assertions.assertThat;

class RecognitionWindowTest {
	private static final OffsetDateTime ACCEPTED = OffsetDateTime.parse("2026-11-30T16:00:00Z");

	@Test
	@DisplayName("[isOpen] Should Allow Compliments Until Seven Days - When Connection Remains Accepted")
	void shouldAllowComplimentsUntilSevenDaysWhenConnectionRemainsAccepted() {
		var connection = connection(true, ACCEPTED);
		assertThat(RecognitionWindow.isOpen(connection, ACCEPTED.minusSeconds(1))).isFalse();
		assertThat(RecognitionWindow.isOpen(connection, ACCEPTED)).isTrue();
		assertThat(RecognitionWindow.isOpen(connection, ACCEPTED.plusDays(7).minusSeconds(1))).isTrue();
		assertThat(RecognitionWindow.isOpen(connection, ACCEPTED.plusDays(7))).isFalse();
	}

	@Test
	@DisplayName("[isOpen] Should Disable Compliments - When Connection Was Never Accepted Or Was Closed")
	void shouldDisableComplimentsWhenConnectionWasNeverAcceptedOrWasClosed() {
		assertThat(RecognitionWindow.isOpen(connection(false, null), ACCEPTED)).isFalse();
		assertThat(RecognitionWindow.isOpen(connection(false, ACCEPTED), ACCEPTED.plusHours(1))).isFalse();
		assertThat(RecognitionWindow.isOpen(connection(true, null), ACCEPTED)).isFalse();
	}

	@Test
	@DisplayName("[isReminderDue] Should Wait For Twenty Four Hours And Stop At Expiration - When Connection Remains Accepted")
	void shouldWaitForTwentyFourHoursAndStopAtExpirationWhenConnectionRemainsAccepted() {
		var connection = connection(true, ACCEPTED);
		assertThat(RecognitionWindow.isReminderDue(connection, ACCEPTED.plusHours(24).minusSeconds(1))).isFalse();
		assertThat(RecognitionWindow.isReminderDue(connection, ACCEPTED.plusHours(24))).isTrue();
		assertThat(RecognitionWindow.isReminderDue(connection, ACCEPTED.plusDays(7))).isFalse();
		assertThat(RecognitionWindow.isReminderDue(connection(false, ACCEPTED), ACCEPTED.plusHours(24))).isFalse();
	}

	private Connection connection(boolean accepted, OffsetDateTime acceptedAt) {
		return new Connection(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), acceptedAt, accepted);
	}
}
