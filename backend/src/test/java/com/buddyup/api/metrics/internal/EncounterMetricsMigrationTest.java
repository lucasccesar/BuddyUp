package com.buddyup.api.metrics.internal;

import java.time.OffsetDateTime;
import java.util.List;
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
class EncounterMetricsMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Keep The Original First Fill - When Upgrading Existing Accepted Invitations With A Replacement")
	void shouldKeepOriginalFirstFillWhenUpgradingExistingAcceptedInvitationsWithReplacement() {
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("24").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		var source = "metrics-upgrade";
		var game = UUID.randomUUID();
		var mode = UUID.randomUUID();
		var owner = UUID.randomUUID();
		var first = UUID.randomUUID();
		var replacement = UUID.randomUUID();
		var publication = UUID.randomUUID();
		var position = UUID.randomUUID();
		var openedAt = OffsetDateTime.parse("2026-12-01T18:00:00Z");
		for (UUID player : List.of(owner, first, replacement)) {
			jdbc.update("insert into buddyup.account (id, state, created_at) values (?, 'ACTIVE', ?)", player, openedAt);
		}
		jdbc.update("insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active) values (?,?,'Game','game',true)",
				source, game);
		jdbc.update("""
				insert into buddyup.catalog_game_modes (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,'Casual','casual',5,false,false,true)
				""", source, mode, game);
		jdbc.update("""
				insert into buddyup.spot_publication
				    (id,owner_id,source_catalog,game_id,mode_id,status,revision,created_at,expires_at,finished_at)
				values (?,?,?,?,?,'FULL',4,?,?,?)
				""", publication, owner, source, game, mode, openedAt, openedAt.plusMinutes(20), openedAt.plusMinutes(3));
		jdbc.update("""
				insert into buddyup.spot_publication_position (id,publication_id,quantity,occupied,requirements,display_order)
				values (?,?,1,1,'{}',0)
				""", position, publication);
		UUID originalId = UUID.randomUUID();
		UUID replacementId = UUID.randomUUID();
		UUID firstAvailability = availability(jdbc, source, game, first, openedAt);
		UUID nextAvailability = availability(jdbc, source, game, replacement, openedAt);
		jdbc.update("""
				insert into buddyup.spot_invitation
				    (id, availability_id, inviter_id, recipient_id, publication_id, position_id, status, close_reason,
				     created_at, expires_at, accepted_at, closed_at)
				values (?, ?, ?, ?, ?, ?, 'CLOSED', 'PARTICIPANT_LEFT', ?, ?, ?, ?),
				       (?, ?, ?, ?, ?, ?, 'ACCEPTED', null, ?, ?, ?, null)
				""", originalId, firstAvailability, owner, first, publication, position, openedAt,
				openedAt.plusMinutes(30), openedAt.plusMinutes(1), openedAt.plusMinutes(2), replacementId,
				nextAvailability, owner, replacement, publication, position, openedAt.plusMinutes(2),
				openedAt.plusMinutes(32), openedAt.plusMinutes(3));

		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("25").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		assertThat(jdbc.queryForList("select interaction_id from buddyup.metric_encounter_acceptance", UUID.class))
				.containsExactlyInAnyOrder(originalId, replacementId);
		assertThat(jdbc.queryForList("select interaction_id from buddyup.metric_vacancy_first_fill where position_id = ?",
				UUID.class, position)).containsExactly(originalId);
	}

	private UUID availability(JdbcTemplate jdbc, String source, UUID game, UUID player, OffsetDateTime openedAt) {
		UUID id = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.spot_availability (id, player_id, source_catalog, game_id, status, revision, created_at, expires_at)
				values (?, ?, ?, ?, 'ACTIVE', 1, ?, ?)
				""", id, player, source, game, openedAt, openedAt.plusMinutes(20));
		return id;
	}
}
