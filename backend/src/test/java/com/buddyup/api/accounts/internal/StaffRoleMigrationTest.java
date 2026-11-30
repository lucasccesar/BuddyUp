package com.buddyup.api.accounts.internal;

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
class StaffRoleMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Preserve Sessions And Email Proofs - When Upgrading From Version Seven")
	void shouldPreserveSessionsAndEmailProofsWhenUpgradingFromVersionSeven() {
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("7").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		UUID account = UUID.randomUUID();
		UUID session = UUID.randomUUID();
		UUID proof = UUID.randomUUID();
		jdbc.update("insert into buddyup.account (id, state, created_at) values (?, 'ACTIVE', now())", account);
		jdbc.update("""
				insert into buddyup.account_session (id, account_id, token_digest, channel, remember_me, session_epoch, last_seen_at)
				values (?, ?, 'session-digest', 'WEB', false, 0, now())
				""", session, account);
		jdbc.update("""
				insert into buddyup.auth_challenge (id, account_id, session_id, email_normalized, kind, secret_digest,
				    created_at, expires_at) values (?, ?, ?, 'owner@example.test', 'REAUTH_CHANGE_EMAIL', 'email-proof',
				    now(), now() + interval '5 minutes')
				""", proof, account, session);

		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("8").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		assertThat(jdbc.queryForObject("select account_id from buddyup.account_session where id = ?", UUID.class, session))
				.isEqualTo(account);
		assertThat(jdbc.queryForObject("select secret_digest from buddyup.auth_challenge where id = ?", String.class, proof))
				.isEqualTo("email-proof");
		assertThat(jdbc.queryForObject("select count(*) from buddyup.account_staff_role", Long.class)).isZero();
	}
}
