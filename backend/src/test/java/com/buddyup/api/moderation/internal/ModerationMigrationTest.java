package com.buddyup.api.moderation.internal;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.testing.PostgresTestContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class ModerationMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Preserve And Protect Existing Chat Evidence - When Upgrading From Version Nineteen")
	void shouldPreserveAndProtectExistingChatEvidenceWhenUpgradingFromVersionNineteen() {
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("19").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		var reporter = UUID.randomUUID();
		var author = UUID.randomUUID();
		var message = UUID.randomUUID();
		var interaction = UUID.randomUUID();
		var evidence = UUID.randomUUID();
		jdbc.update("insert into buddyup.account (id, state, created_at) values (?, 'ACTIVE', now()), (?, 'ACTIVE', now())",
				reporter, author);
		jdbc.update("""
				insert into buddyup.chat_message_evidence
				    (id, interaction_id, message_id, reporter_id, author_id, revision, body, message_created_at, captured_at)
				values (?, ?, ?, ?, ?, 1, 'Preserved text', now(), now())
				""", evidence, interaction, message, reporter, author);

		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("20").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		String insert = """
				insert into buddyup.moderation_report
				    (id, reporter_id, target_type, target_id, interaction_id, source_revision, reason, created_at,
				        evidence_schema_version)
				values (?, ?, 'CHAT_MESSAGE', ?, ?, ?, 'Review', now(), 1)
				""";
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), reporter, message, interaction, 2))
				.isInstanceOf(DataIntegrityViolationException.class);
		jdbc.update(insert, UUID.randomUUID(), reporter, message, interaction, 1);
		assertThatThrownBy(() -> jdbc.update("delete from buddyup.chat_message_evidence where id = ?", evidence))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(jdbc.queryForObject("select body from buddyup.chat_message_evidence where id = ?", String.class, evidence))
				.isEqualTo("Preserved text");
	}
}
