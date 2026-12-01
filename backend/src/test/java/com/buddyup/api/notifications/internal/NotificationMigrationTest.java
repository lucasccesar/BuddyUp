package com.buddyup.api.notifications.internal;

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
class NotificationMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Preserve Existing Inbox Notices - When Upgrading From Version Twenty-One")
	void shouldPreserveExistingInboxNoticesWhenUpgradingFromVersionTwentyOne() {
		var source = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(source).defaultSchema("public").target("21").load().migrate();
		var jdbc = new JdbcTemplate(source);
		UUID account = UUID.randomUUID();
		UUID notice = UUID.randomUUID();
		UUID interaction = UUID.randomUUID();
		jdbc.update("insert into buddyup.account (id, state, created_at) values (?, 'ACTIVE', now())", account);
		jdbc.update("""
				insert into buddyup.activity_notice (id, recipient_id, kind, interaction_id, publication_revision, created_at)
				values (?, ?, 'COMPLIMENT_REMINDER', ?, 0, now())
				""", notice, account, interaction);

		assertThat(Flyway.configure().dataSource(source).defaultSchema("public").target("22").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		assertThat(jdbc.queryForObject("""
				select interaction_id from buddyup.activity_notice
				where id = ? and recipient_id = ? and read_at is null and email_sent_at is null
				""", UUID.class, notice, account)).isEqualTo(interaction);
		assertThat(jdbc.queryForObject("select count(*) from buddyup.notification_push_delivery", Integer.class)).isZero();
	}
}
