package com.buddyup.api.chat.internal;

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
class ChatMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Preserve Existing Interactions And Messages - When Upgrading The Chat Schema")
	void shouldPreserveExistingInteractionsAndMessagesWhenUpgradingTheChatSchema() {
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("18").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		var now = OffsetDateTime.parse("2026-11-30T16:00:00Z");
		var owner = UUID.randomUUID();
		var candidate = UUID.randomUUID();
		var game = UUID.randomUUID();
		var mode = UUID.randomUUID();
		var publication = UUID.randomUUID();
		var application = UUID.randomUUID();
		jdbc.update("insert into buddyup.account (id, state, created_at) values (?, 'ACTIVE', ?), (?, 'ACTIVE', ?)",
				owner, now, candidate, now);
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values ('chat-migration', ?, 'Old Game', 'old-game', true)
				""", game);
		jdbc.update("""
				insert into buddyup.catalog_game_modes (source_catalog, id, game_id, name, code, uses_roles, is_ranked, is_active)
				values ('chat-migration', ?, ?, 'Old Mode', 'default', false, false, true)
				""", mode, game);
		jdbc.update("""
				insert into buddyup.spot_publication
				    (id, owner_id, source_catalog, game_id, mode_id, status, revision, created_at, expires_at)
				values (?, ?, 'chat-migration', ?, ?, 'OPEN', 1, ?, ?)
				""", publication, owner, game, mode, now, now.plusMinutes(20));
		jdbc.update("""
				insert into buddyup.spot_application (id, publication_id, applicant_id, status, created_at, expires_at)
				values (?, ?, ?, 'PENDING', ?, ?)
				""", application, publication, candidate, now, now.plusMinutes(20));

		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("19").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		assertThat(jdbc.queryForObject("""
				select closes_at from buddyup.chat_window where id = ? and first_player_id = ? and second_player_id = ?
				""", OffsetDateTime.class, application, candidate, owner)).isEqualTo(now.plusMinutes(20));
		assertThat(jdbc.queryForObject("select count(*) from buddyup.chat_message", Integer.class)).isZero();
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("25").load().migrate();
		jdbc.update("insert into buddyup.chat_conversation (interaction_id, last_change) values (?, 1)", application);
		var message = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.chat_message (interaction_id, id, author_id, position, body, created_at)
				values (?, ?, ?, 1, 'Existing message', ?)
				""", application, message, owner, now);
		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("26").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		assertThat(jdbc.queryForObject("select body from buddyup.chat_message where id = ?", String.class, message))
				.isEqualTo("Existing message");
		assertThat(new ChatRepository(jdbc).readThrough(application, candidate)).isZero();
	}
}
