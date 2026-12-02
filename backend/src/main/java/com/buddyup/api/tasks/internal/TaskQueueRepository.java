package com.buddyup.api.tasks.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.tasks.TaskOrigin;

@Repository
class TaskQueueRepository {
	private final JdbcTemplate jdbc;

	TaskQueueRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	UUID enqueue(String type, String key, String payload, TaskOrigin origin, OffsetDateTime expiresAt,
			OffsetDateTime availableAt, OffsetDateTime now) {
		return jdbc.queryForObject("""
				insert into buddyup.persistent_task
				(id, task_type, deduplication_key, payload, origin_type, origin_id, status, created_at, available_at, expires_at,
				 attempt_count, max_attempts)
				values (?, ?, ?, ?::jsonb, ?, ?, 'PENDING', ?, ?, ?, 0, 8)
				on conflict (task_type, deduplication_key) do update set deduplication_key = excluded.deduplication_key
				returning id
				""", UUID.class, UUID.randomUUID(), type, key, payload, origin == null ? null : origin.type(),
				origin == null ? null : origin.id(), now, availableAt, expiresAt);
	}

	List<PersistentTask> claim(UUID leaseOwner, OffsetDateTime now, OffsetDateTime leaseUntil,
			int batchSize, List<String> taskTypes) {
		if (taskTypes.isEmpty()) return List.of();
		return jdbc.query("""
				with picked as (
				    select id from buddyup.persistent_task
				    where task_type = any(?) and expires_at > ? and available_at <= ?
				      and attempt_count < max_attempts
				      and (status = 'PENDING' or (status = 'RUNNING' and lease_until <= ?))
				    order by available_at, created_at, id
				    limit ? for update skip locked
				)
				update buddyup.persistent_task task
				set status = 'RUNNING', lease_owner = ?, lease_until = ?, attempt_count = task.attempt_count + 1
				from picked where task.id = picked.id
				returning task.id, task.task_type, task.payload, task.attempt_count, task.max_attempts,
				          task.expires_at
				""", (row, index) -> new PersistentTask(row.getObject("id", UUID.class), row.getString("task_type"),
				row.getString("payload"), row.getInt("attempt_count"), row.getInt("max_attempts"),
				row.getObject("expires_at", OffsetDateTime.class)), taskTypes.toArray(String[]::new), now, now,
				now, batchSize, leaseOwner, leaseUntil);
	}

	OffsetDateTime oldestAvailableTask(OffsetDateTime now) {
		return jdbc.query("""
				select available_at from buddyup.persistent_task
				where status in ('PENDING', 'RUNNING') and available_at <= ? and expires_at > ?
				  and attempt_count < max_attempts and (status = 'PENDING' or lease_until <= ?)
				order by available_at, created_at, id
				limit 1
				""", rows -> rows.next() ? rows.getObject("available_at", OffsetDateTime.class) : null, now, now, now);
	}

	void expireAndDeadLetter(OffsetDateTime now) {
		jdbc.update("""
				update buddyup.persistent_task set status = 'EXPIRED', lease_owner = null, lease_until = null
				where status in ('PENDING', 'RUNNING') and expires_at <= ?
				""", now);
		jdbc.update("""
				update buddyup.persistent_task set status = 'DEAD', lease_owner = null, lease_until = null
				where status = 'RUNNING' and lease_until <= ? and attempt_count >= max_attempts
				""", now);
	}

	void complete(UUID id, UUID leaseOwner, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.persistent_task set status = 'COMPLETED', completed_at = ?,
				       lease_owner = null, lease_until = null
				where id = ? and status = 'RUNNING' and lease_owner = ?
				""", now, id, leaseOwner);
	}

	void fail(PersistentTask task, UUID leaseOwner, OffsetDateTime availableAt, OffsetDateTime now) {
		String status = !task.expiresAt().isAfter(availableAt) ? "EXPIRED"
				: task.attemptCount() >= task.maxAttempts() ? "DEAD" : "PENDING";
		jdbc.update("""
				update buddyup.persistent_task set status = ?, available_at = ?, last_failed_at = ?,
				       lease_owner = null, lease_until = null
				where id = ? and status = 'RUNNING' and lease_owner = ?
				""", status, availableAt, now, task.id(), leaseOwner);
	}

	record PersistentTask(UUID id, String type, String payload, int attemptCount, int maxAttempts,
			OffsetDateTime expiresAt) {}
}
