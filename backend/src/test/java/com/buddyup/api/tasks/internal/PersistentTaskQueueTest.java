package com.buddyup.api.tasks.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.tasks.TaskHandler;
import com.buddyup.api.tasks.TaskOrigin;
import com.buddyup.api.tasks.TaskQueue;
import com.buddyup.api.testing.PostgresTestContainer;
import com.buddyup.api.testing.TestClock;

import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static java.util.concurrent.TimeUnit.SECONDS;

@Testcontainers
@SpringBootTest(properties = {"buddyup.tasks.poll-ms=3600000", "buddyup.tasks.retry-base-seconds=1"})
class PersistentTaskQueueTest {
	private static final String TASK_TYPE = "test.delivery";
	private static final Instant START = Instant.parse("2026-11-30T15:00:00Z");

	@Container
	@ServiceConnection
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@DynamicPropertySource
	static void testProperties(DynamicPropertyRegistry registry) {
		registry.add("buddyup.registration.code-key", () -> "test-only-registration-key-0123456789");
	}

	@Autowired TaskQueue queue;
	@Autowired TaskQueueRepository repository;
	@Autowired PersistentTaskWorker worker;
	@Autowired JdbcTemplate jdbc;
	@Autowired ObjectMapper json;
	@Autowired TestTaskHandler handler;
	@Autowired TestClock clock;

	@BeforeEach
	void reset() {
		clock.setInstant(START);
		jdbc.update("delete from buddyup.persistent_task");
		jdbc.execute("create table if not exists buddyup.test_task_effect (task_id uuid primary key)");
		jdbc.update("delete from buddyup.test_task_effect");
		handler.reset();
	}

	@Test
	@DisplayName("[enqueue] Should Return The Existing Task - When Delivery Is Requested Twice")
	void shouldReturnExistingTaskWhenDeliveryIsRequestedTwice() {
		String key = UUID.randomUUID().toString();
		OffsetDateTime expiresAt = OffsetDateTime.now(clock).plusHours(1);
		UUID first = queue.enqueue(TASK_TYPE, key, json.createObjectNode().put("value", "first"), null,
				expiresAt);
		UUID duplicate = queue.enqueue(TASK_TYPE, key, json.createObjectNode().put("value", "second"), null,
				expiresAt);

		assertThat(duplicate).isEqualTo(first);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.persistent_task where deduplication_key = ?",
				Integer.class, key)).isEqualTo(1);
	}

	@Test
	@DisplayName("[enqueue] Should Keep Channel States Separate And Linked - When Deliveries Share An Activity")
	void shouldKeepChannelStatesSeparateAndLinkedWhenDeliveriesShareAnActivity() {
		UUID activityId = UUID.randomUUID();
		var origin = new TaskOrigin("matchmaking.application", activityId);
		String key = "application:" + activityId;
		OffsetDateTime expiresAt = OffsetDateTime.now(clock).plusHours(1);
		UUID internalId = queue.enqueue("notification.in_app", key,
				json.createObjectNode().put("activityId", activityId.toString()), origin, expiresAt);
		UUID pushId = queue.enqueue("notification.push", key,
				json.createObjectNode().put("activityId", activityId.toString()), origin, expiresAt);

		assertThat(pushId).isNotEqualTo(internalId);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.persistent_task where origin_type = ? and origin_id = ?",
				Integer.class, origin.type(), activityId)).isEqualTo(2);
		jdbc.update("update buddyup.persistent_task set status = 'COMPLETED', completed_at = ? where id = ?",
				OffsetDateTime.now(clock), internalId);
		assertThat(jdbc.queryForObject("select status from buddyup.persistent_task where id = ?", String.class,
				internalId)).isEqualTo("COMPLETED");
		assertThat(jdbc.queryForObject("select status from buddyup.persistent_task where id = ?", String.class,
				pushId)).isEqualTo("PENDING");
	}

	@Test
	@DisplayName("[processBatch] Should Recover A Leased Task - When A Worker Restarts")
	void shouldRecoverLeasedTaskWhenWorkerRestarts() {
		UUID taskId = enqueue("restart-" + UUID.randomUUID());
		jdbc.update("insert into buddyup.test_task_effect (task_id) values (?)", taskId);
		jdbc.update("""
				update buddyup.persistent_task set status = 'RUNNING', lease_owner = ?,
				       lease_until = ?, attempt_count = 1 where id = ?
				""", UUID.randomUUID(), OffsetDateTime.now(clock).minusSeconds(1), taskId);

		worker.processBatch();

		assertThat(status(taskId)).isEqualTo("COMPLETED");
		assertThat(effectCount(taskId)).isEqualTo(1);
		assertThat(attemptCount(taskId)).isEqualTo(2);
	}

	@Test
	@DisplayName("[sample] Should Measure The Oldest Eligible Task - When The Queue Contains Other States")
	void shouldMeasureOldestEligibleTaskWhenTheQueueContainsOtherStates() {
		var now = OffsetDateTime.now(clock);
		queue.enqueueAt(TASK_TYPE, "future", json.createObjectNode(), null, now.plusMinutes(1), now.plusHours(1));
		queue.enqueue(TASK_TYPE, "expired", json.createObjectNode(), null, now.plusSeconds(5));
		UUID leased = enqueue("leased");
		clock.setInstant(START.plusSeconds(10));
		enqueue("waiting");
		jdbc.update("""
				update buddyup.persistent_task set status = 'RUNNING', lease_owner = ?,
				       lease_until = ?, attempt_count = 1 where id = ?
				""", UUID.randomUUID(), now.plusSeconds(40), leased);
		clock.setInstant(START.plusSeconds(30));

		var meters = new SimpleMeterRegistry();
		var metrics = new TaskQueueMetrics(repository, clock, meters);
		metrics.sample();
		assertThat(meters.get("buddyup.tasks.queue.lag").timeGauge().value(SECONDS)).isEqualTo(20);
		assertThat(meters.get("buddyup.tasks.queue.sample.age").timeGauge().value(SECONDS)).isZero();

		clock.setInstant(START.plusSeconds(45));
		assertThat(meters.get("buddyup.tasks.queue.sample.age").timeGauge().value(SECONDS)).isEqualTo(15);
		metrics.sample();
		assertThat(meters.get("buddyup.tasks.queue.lag").timeGauge().value(SECONDS)).isEqualTo(45);

		jdbc.update("delete from buddyup.persistent_task where deduplication_key <> 'future'");
		metrics.sample();
		assertThat(meters.get("buddyup.tasks.queue.lag").timeGauge().value(SECONDS)).isZero();
	}

	@Test
	@DisplayName("[claim] Should Keep An Active Lease Exclusive - When Another Worker Polls")
	void shouldKeepActiveLeaseExclusiveWhenAnotherWorkerPolls() {
		UUID taskId = enqueue("lease-" + UUID.randomUUID());
		OffsetDateTime now = OffsetDateTime.now(clock);
		var firstWorkerTasks = repository.claim(UUID.randomUUID(), now, now.plusMinutes(1), 1, List.of(TASK_TYPE));
		var secondWorkerTasks = repository.claim(UUID.randomUUID(), now.plusSeconds(1), now.plusMinutes(1), 1,
				List.of(TASK_TYPE));

		assertThat(firstWorkerTasks).extracting(TaskQueueRepository.PersistentTask::id).containsExactly(taskId);
		assertThat(secondWorkerTasks).isEmpty();
	}

	@Test
	@DisplayName("[processBatch] Should Retry Without Repeating The Effect - When A Handler Fails")
	void shouldRetryWithoutRepeatingTheEffectWhenHandlerFails() {
		handler.failOnce.set(true);
		UUID taskId = enqueue("retry-" + UUID.randomUUID());

		worker.processBatch();
		assertThat(status(taskId)).isEqualTo("PENDING");
		worker.processBatch();
		assertThat(handler.invocations(taskId)).isEqualTo(1);
		clock.setInstant(START.plusSeconds(1));
		worker.processBatch();

		assertThat(status(taskId)).isEqualTo("COMPLETED");
		assertThat(handler.invocations(taskId)).isEqualTo(2);
		assertThat(effectCount(taskId)).isEqualTo(1);
	}

	@Test
	@DisplayName("[processBatch] Should Expire A Task Without Running It - When The Deadline Is Reached")
	void shouldExpireTaskWithoutRunningItWhenDeadlineIsReached() {
		var deadline = OffsetDateTime.now(clock).plusSeconds(1);
		UUID taskId = queue.enqueue(TASK_TYPE, "expired-" + UUID.randomUUID(), json.createObjectNode(), null, deadline);
		clock.setInstant(deadline.toInstant());

		worker.processBatch();

		assertThat(status(taskId)).isEqualTo("EXPIRED");
		assertThat(handler.invocations(taskId)).isZero();
		assertThat(effectCount(taskId)).isZero();
	}

	private UUID enqueue(String key) {
		return queue.enqueue(TASK_TYPE, key, json.createObjectNode().put("value", "test"), null,
				OffsetDateTime.now(clock).plusHours(1));
	}

	private String status(UUID taskId) {
		return jdbc.queryForObject("select status from buddyup.persistent_task where id = ?", String.class, taskId);
	}

	private Integer attemptCount(UUID taskId) {
		return jdbc.queryForObject("select attempt_count from buddyup.persistent_task where id = ?",
				Integer.class, taskId);
	}

	private Integer effectCount(UUID taskId) {
		return jdbc.queryForObject("select count(*) from buddyup.test_task_effect where task_id = ?",
				Integer.class, taskId);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class TestHandlers {
		@Bean TestTaskHandler testTaskHandler(JdbcTemplate jdbc) { return new TestTaskHandler(jdbc); }

		@Bean
		@Primary
		TestClock taskClock() {
			return new TestClock(START);
		}
	}

	static class TestTaskHandler implements TaskHandler {
		private final JdbcTemplate jdbc;
		private final ConcurrentHashMap<UUID, AtomicInteger> calls = new ConcurrentHashMap<>();
		private final AtomicBoolean failOnce = new AtomicBoolean();

		TestTaskHandler(JdbcTemplate jdbc) { this.jdbc = jdbc; }

		@Override public String taskType() { return TASK_TYPE; }

		@Override
		public void handle(UUID taskId, tools.jackson.databind.JsonNode payload) {
			calls.computeIfAbsent(taskId, ignored -> new AtomicInteger()).incrementAndGet();
			jdbc.update("insert into buddyup.test_task_effect (task_id) values (?) on conflict do nothing", taskId);
			if (failOnce.compareAndSet(true, false)) throw new IllegalStateException("Transient failure");
		}

		int invocations(UUID taskId) {
			return calls.getOrDefault(taskId, new AtomicInteger()).get();
		}

		void reset() { calls.clear(); failOnce.set(false); }
	}
}
