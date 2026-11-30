package com.buddyup.api.matchmaking.internal;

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
class SpotInvitationMigrationTest {
	@Container
	static final PostgreSQLContainer postgres = PostgresTestContainer.create();

	@Test
	@DisplayName("[migrate] Should Link Invitations To Existing Publications - When Upgrading From Version Nine")
	void shouldLinkInvitationsToExistingPublicationsWhenUpgradingFromVersionNine() {
		var source = "spot-invitation-upgrade";
		var owner = UUID.randomUUID();
		var player = UUID.randomUUID();
		var game = UUID.randomUUID();
		var mode = UUID.randomUUID();
		var publication = UUID.randomUUID();
		var position = UUID.randomUUID();
		var dataSource = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
		Flyway.configure().dataSource(dataSource).defaultSchema("public").target("9").load().migrate();
		var jdbc = new JdbcTemplate(dataSource);
		jdbc.update("insert into buddyup.account (id,state,created_at) values (?,'ACTIVE',now()), (?,'ACTIVE',now())",
				owner, player);
		jdbc.update("insert into buddyup.catalog_games (source_catalog,id,name,slug,is_active) values (?,?,'Game','game',true)",
				source, game);
		jdbc.update("""
				insert into buddyup.catalog_game_modes (source_catalog,id,game_id,name,code,team_size,uses_roles,is_ranked,is_active)
				values (?,?,?,'Casual','casual',5,false,false,true)
				""", source, mode, game);
		jdbc.update("""
				insert into buddyup.spot_publication
				    (id,owner_id,source_catalog,game_id,mode_id,status,revision,created_at,expires_at)
				values (?,?,?,?,?,'OPEN',1,now(),now() + interval '20 minutes')
				""", publication, owner, source, game, mode);
		jdbc.update("""
				insert into buddyup.spot_publication_position (id,publication_id,quantity,requirements,display_order)
				values (?,?,1,'{}',0)
				""", position, publication);

		assertThat(Flyway.configure().dataSource(dataSource).defaultSchema("public").target("10").load().migrate().migrationsExecuted)
				.isEqualTo(1);
		var item = UUID.randomUUID();
		jdbc.update("""
				insert into buddyup.spot_availability (id,player_id,source_catalog,game_id,status,revision,created_at,expires_at)
				values (?,?,?,?,'ACTIVE',1,now(),now() + interval '20 minutes')
				""", item, player, source, game);
		var insert = """
				insert into buddyup.spot_invitation
				    (id,availability_id,inviter_id,recipient_id,publication_id,position_id,status,created_at,expires_at)
				values (?,?,?,?,?,?,'PENDING',now(),now() + interval '30 minutes')
				""";
		assertThat(jdbc.update(insert, UUID.randomUUID(), item, owner, player, publication, position)).isEqualTo(1);
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), item, owner, player, publication, null))
				.isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_spot_invitation_position");
		assertThat(jdbc.queryForObject("select occupied from buddyup.spot_publication_position where id = ?", Integer.class,
				position)).isZero();
	}
}
