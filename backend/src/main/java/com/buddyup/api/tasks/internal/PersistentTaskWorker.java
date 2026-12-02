package com.buddyup.api.tasks.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.buddyup.api.tasks.TaskHandler;

import tools.jackson.databind.ObjectMapper;

@Component
class PersistentTaskWorker {
	private static final Logger LOG = LoggerFactory.getLogger(PersistentTaskWorker.class);
	private final TaskQueueRepository repository;
	private final ObjectMapper json;
	private final Clock clock;
	private final Map<String, TaskHandler> handlers;
	private final int batchSize;
	private final Duration leaseDuration;
	private final Duration retryBase;
	private final Counter failures;
	private final UUID leaseOwner = UUID.randomUUID();

	PersistentTaskWorker(TaskQueueRepository repository, ObjectMapper json, Clock clock, List<TaskHandler> handlers,
			MeterRegistry meters,
			@Value("${buddyup.tasks.batch-size:16}") int batchSize,
			@Value("${buddyup.tasks.lease-seconds:60}") long leaseSeconds,
			@Value("${buddyup.tasks.retry-base-seconds:5}") long retryBaseSeconds) {
		this.repository = repository;
		this.json = json;
		this.clock = clock;
		this.handlers = handlers.stream().collect(Collectors.toUnmodifiableMap(TaskHandler::taskType,
				Function.identity()));
		if (batchSize < 1 || leaseSeconds < 1 || retryBaseSeconds < 1) {
			throw new IllegalArgumentException("Task worker settings must be positive");
		}
		this.batchSize = batchSize;
		this.leaseDuration = Duration.ofSeconds(leaseSeconds);
		this.retryBase = Duration.ofSeconds(retryBaseSeconds);
		this.failures = Counter.builder("buddyup.tasks.attempt.failures")
				.description("Persistent task attempts that threw an error")
				.register(meters);
	}

	@Scheduled(fixedDelayString = "${buddyup.tasks.poll-ms:1000}")
	void poll() {
		processBatch();
	}

	void processBatch() {
		OffsetDateTime now = OffsetDateTime.now(clock);
		repository.expireAndDeadLetter(now);
		if (handlers.isEmpty()) return;
		List<TaskQueueRepository.PersistentTask> tasks = repository.claim(leaseOwner, now,
				now.plus(leaseDuration), batchSize, handlers.keySet().stream().sorted().toList());
		for (var task : tasks) process(task);
	}

	private void process(TaskQueueRepository.PersistentTask task) {
		try {
			handlers.get(task.type()).handle(task.id(), json.readTree(task.payload()));
			repository.complete(task.id(), leaseOwner, OffsetDateTime.now(clock));
		} catch (Exception failure) {
			failures.increment();
			OffsetDateTime now = OffsetDateTime.now(clock);
			long delay = retryBase.multipliedBy(1L << Math.min(task.attemptCount() - 1, 10)).toSeconds();
			LOG.atWarn()
					.addKeyValue("event_name", "persistent_task_failed")
					.addKeyValue("task_type", task.type())
					.addKeyValue("task_attempt", task.attemptCount())
					.log("Persistent task failed");
			repository.fail(task, leaseOwner, now.plusSeconds(delay), now);
		}
	}
}
