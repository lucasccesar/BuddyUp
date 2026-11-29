package com.buddyup.api.accounts.internal;

import java.sql.DriverManager;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class PlayerProfileMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

	@Test
	@DisplayName("[migrate] Should Preserve Existing Profiles - When Upgrading From Version Four")
	void shouldPreserveExistingProfilesWhenUpgradingFromVersionFour() throws Exception {
		var config = Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(),
				postgres.getPassword()).defaultSchema("public");
		config.target("4").load().migrate();
		UUID accountId = UUID.randomUUID();
		try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(),
				postgres.getUsername(), postgres.getPassword())) {
			try (var account = connection.prepareStatement("""
					insert into buddyup.account (id, email_normalized, state, created_at)
					values (?, ?, 'ACTIVE', now())
					""")) {
				account.setObject(1, accountId);
				account.setString(2, accountId + "@example.test");
				account.executeUpdate();
			}
			try (var profile = connection.prepareStatement("""
					insert into buddyup.player_profile
					(account_id, display_name, nickname, nickname_key, country_or_region_code)
					values (?, 'Existing', 'ExistingPlayer', 'existingplayer', 'BR')
					""")) {
				profile.setObject(1, accountId);
				profile.executeUpdate();
			}
		}
		Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(),
				postgres.getPassword()).defaultSchema("public").load().migrate();
		try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(),
				postgres.getUsername(), postgres.getPassword());
				var profile = connection.prepareStatement("""
					select display_name, nickname, avatar_url from buddyup.player_profile where account_id = ?
					""")) {
			profile.setObject(1, accountId);
			try (var row = profile.executeQuery()) {
				assertThat(row.next()).isTrue();
				assertThat(row.getString("display_name")).isEqualTo("Existing");
				assertThat(row.getString("nickname")).isEqualTo("ExistingPlayer");
				assertThat(row.getString("avatar_url")).isNull();
			}
		}
	}
}
