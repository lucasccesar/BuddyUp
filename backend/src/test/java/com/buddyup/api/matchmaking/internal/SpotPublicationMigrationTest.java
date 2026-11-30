package com.buddyup.api.matchmaking.internal;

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
class SpotPublicationMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Preserve Existing Account And Mode Data - When Upgrading From Version Six")
	void shouldPreserveExistingAccountAndModeDataWhenUpgradingFromVersionSix() {
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("6").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		UUID owner = UUID.randomUUID();
		UUID game = UUID.randomUUID();
		UUID mode = UUID.randomUUID();
		jdbc.update("insert into buddyup.account (id, state, created_at) values (?, 'ACTIVE', now())", owner);
		jdbc.update("""
				insert into buddyup.catalog_games (source_catalog, id, name, slug, is_active)
				values ('spot-migration', ?, 'Existing Game', 'existing-game', true)
				""", game);
		jdbc.update("""
				insert into buddyup.catalog_game_modes
				    (source_catalog, id, game_id, name, code, uses_roles, is_ranked, is_active)
				values ('spot-migration', ?, ?, 'Existing Mode', 'default', false, false, true)
				""", mode, game);
		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("7").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		assertThat(jdbc.update("""
				insert into buddyup.spot_publication
				    (id, owner_id, source_catalog, game_id, mode_id, status, revision, created_at, expires_at)
				values (?, ?, 'spot-migration', ?, ?, 'OPEN', 1, now(), now() + interval '20 minutes')
				""", UUID.randomUUID(), owner, game, mode)).isEqualTo(1);
	}
}
