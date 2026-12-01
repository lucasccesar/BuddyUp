package com.buddyup.api.matchmaking.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.buddyup.api.testing.TestClock;

import static org.assertj.core.api.Assertions.assertThat;

class SpotPublicationExpiryTest {
	@Test
	@DisplayName("[effectiveAt] Should Expire An Open Publication - When The Clock Reaches The Deadline")
	void shouldExpireOpenPublicationWhenClockReachesDeadline() {
		var clock = new TestClock(Instant.parse("2026-11-30T15:00:00Z"));
		var createdAt = OffsetDateTime.now(clock);
		var deadline = createdAt.plusMinutes(20);
		var publication = new PublicationRow(UUID.randomUUID(), PublicationKind.SPOT_GROUP,
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
				PublicationStatus.OPEN, null, 4, createdAt, deadline, PublicationVisibility.VISIBLE);

		clock.setInstant(deadline.toInstant().minusNanos(1));
		assertThat(publication.effectiveAt(OffsetDateTime.now(clock)).status()).isEqualTo(PublicationStatus.OPEN);

		clock.setInstant(deadline.toInstant());
		var expired = publication.effectiveAt(OffsetDateTime.now(clock));
		assertThat(expired.status()).isEqualTo(PublicationStatus.EXPIRED);
		assertThat(expired.revision()).isEqualTo(5);
		assertThat(expired.expiresAt()).isEqualTo(deadline);
		assertThat(expired.effectiveAt(OffsetDateTime.now(clock).plusSeconds(1))).isEqualTo(expired);
	}
}
