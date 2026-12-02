package com.buddyup.api.tasks.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

@Component
@Profile("observability")
class TaskQueueMetrics {
	private static final Logger LOG = LoggerFactory.getLogger(TaskQueueMetrics.class);
	private final TaskQueueRepository repository;
	private final Clock clock;
	private volatile Sample sample;

	TaskQueueMetrics(TaskQueueRepository repository, Clock clock, MeterRegistry meters) {
		this.repository = repository;
		this.clock = clock;
		this.sample = new Sample(clock.instant(), Double.NaN);
		TimeGauge.builder("buddyup.tasks.queue.lag", this, MILLISECONDS, metrics -> metrics.sample.lagMillis())
				.description("Wait of the oldest eligible persistent task at the last successful sample")
				.register(meters);
		TimeGauge.builder("buddyup.tasks.queue.sample.age", this, MILLISECONDS, TaskQueueMetrics::sampleAgeMillis)
				.description("Time since the last successful queue sample, or since startup before the first sample")
				.register(meters);
	}

	@Scheduled(fixedDelayString = "${buddyup.tasks.metrics-sample-ms:15000}")
	void sample() {
		var now = OffsetDateTime.now(clock);
		try {
			var availableAt = repository.oldestAvailableTask(now);
			long lag = availableAt == null ? 0 : Duration.between(availableAt, now).toMillis();
			sample = new Sample(now.toInstant(), lag);
		} catch (DataAccessException unavailable) {
			LOG.atWarn().addKeyValue("event_name", "task_queue_sample_failed").log("Task queue sample failed");
		}
	}

	private double sampleAgeMillis() {
		return Math.max(0, Duration.between(sample.at(), clock.instant()).toMillis());
	}

	private record Sample(Instant at, double lagMillis) {}
}
