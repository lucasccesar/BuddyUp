package com.buddyup.api.social.internal;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.buddyup.api.testing.PostgresTestContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class FriendshipMigrationTest {

	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Support Existing Accounts And Enforce One Active Pair - When Upgrading From Version Eight")
	void shouldSupportExistingAccountsAndEnforceOneActivePairWhenUpgradingFromVersionEight() {
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("8").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		var requester = UUID.randomUUID();
		var recipient = UUID.randomUUID();
		jdbc.update("insert into buddyup.account (id, state, created_at) values (?, 'ACTIVE', now()), (?, 'ACTIVE', now())",
				requester, recipient);

		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("9").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		String insert = """
				insert into buddyup.friendship (id, requester_id, recipient_id, status, created_at, updated_at)
				values (?, ?, ?, 'PENDING', now(), now())
				""";
		assertThat(jdbc.update(insert, UUID.randomUUID(), requester, recipient)).isEqualTo(1);
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), recipient, requester))
				.isInstanceOf(DuplicateKeyException.class).hasMessageContaining("uq_friendship_active_pair");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.account where id in (?, ?)", Long.class,
				requester, recipient)).isEqualTo(2L);
	}
}
