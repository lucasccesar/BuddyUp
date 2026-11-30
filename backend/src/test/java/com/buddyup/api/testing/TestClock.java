package com.buddyup.api.testing;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public final class TestClock extends Clock {
	private final AtomicReference<Instant> instant;
	private final ZoneId zone;

	public TestClock(Instant instant) {
		this(new AtomicReference<>(Objects.requireNonNull(instant)), ZoneOffset.UTC);
	}

	private TestClock(AtomicReference<Instant> instant, ZoneId zone) {
		this.instant = instant;
		this.zone = zone;
	}

	public void setInstant(Instant value) {
		instant.set(Objects.requireNonNull(value));
	}

	@Override
	public Instant instant() {
		return instant.get();
	}

	@Override
	public ZoneId getZone() {
		return zone;
	}

	@Override
	public Clock withZone(ZoneId zone) {
		return new TestClock(instant, Objects.requireNonNull(zone));
	}
}
