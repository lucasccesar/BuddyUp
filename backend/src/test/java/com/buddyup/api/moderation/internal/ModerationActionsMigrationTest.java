package com.buddyup.api.moderation.internal;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.testing.PostgresTestContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class ModerationActionsMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Preserve Reports And Backfill Suspensions - When Upgrading From Version Twenty")
	void shouldPreserveReportsAndBackfillSuspensionsWhenUpgradingFromVersionTwenty() {
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("20").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		var active = UUID.randomUUID();
		var suspended = UUID.randomUUID();
		var report = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.account (id, state, created_at)
				values (?, 'ACTIVE', now()), (?, 'SUSPENDED', now())
				""", active, suspended);
		jdbc.update("""
				insert into buddyup.moderation_report
				    (id, reporter_id, target_type, target_id, reason, created_at, evidence_schema_version, evidence_snapshot)
				values (?, ?, 'PROFILE', ?, 'Review', now(), 1, '{"name":"Reported profile"}')
				""", report, active, suspended);

		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("21").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		assertThat(jdbc.queryForObject("select suspended_at from buddyup.account where id = ?", OffsetDateTime.class, suspended))
				.isNotNull();
		assertThat(jdbc.queryForObject("select suspended_at from buddyup.account where id = ?", OffsetDateTime.class, active))
				.isNull();
		assertThat(jdbc.queryForObject("select evidence_snapshot->>'name' from buddyup.moderation_report where id = ?",
				String.class, report)).isEqualTo("Reported profile");
	}
}
