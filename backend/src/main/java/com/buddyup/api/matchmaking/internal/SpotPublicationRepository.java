package com.buddyup.api.matchmaking.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.catalog.MatchmakingCatalog.Mode;

import tools.jackson.databind.ObjectMapper;

@Repository
class SpotPublicationRepository {
	private static final String SELECT_PUBLICATION = """
			select id, owner_id, md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid as game_id,
			       md5(jsonb_build_array('game_modes', source_catalog, mode_id)::text)::uuid as mode_id,
			       status, close_reason, revision, created_at, expires_at
			from buddyup.spot_publication where id = ?
			""";

	private final JdbcTemplate jdbc;
	private final ObjectMapper json;

	SpotPublicationRepository(JdbcTemplate jdbc, ObjectMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	void expirePrevious(UUID ownerId, Mode mode, OffsetDateTime now) {
		jdbc.update("""
				with expired as (
				    update buddyup.spot_publication set status = 'EXPIRED', revision = revision + 1
				    where owner_id = ? and source_catalog = ? and game_id = ? and status = 'OPEN' and expires_at <= ?
				    returning id
				)
				update buddyup.spot_application set status = 'EXPIRED'
				where publication_id in (select id from expired) and status in ('PENDING', 'RECONFIRMATION_REQUIRED')
				""", ownerId, mode.sourceCatalog(), mode.rawGameId(), now);
	}

	boolean insert(UUID id, UUID ownerId, Mode mode, OffsetDateTime createdAt, OffsetDateTime expiresAt) {
		return jdbc.update("""
				insert into buddyup.spot_publication
				    (id, owner_id, source_catalog, game_id, mode_id, status, revision, created_at, expires_at)
				values (?, ?, ?, ?, ?, 'OPEN', 1, ?, ?)
				on conflict (owner_id, source_catalog, game_id) where status = 'OPEN' do nothing
				""", id, ownerId, mode.sourceCatalog(), mode.rawGameId(), mode.rawModeId(), createdAt, expiresAt) == 1;
	}

	PublicationRow find(UUID id, boolean lock) {
		return jdbc.query(SELECT_PUBLICATION + (lock ? "for update" : ""), this::publication, id)
				.stream().findFirst().orElse(null);
	}

	List<PublicationPositionRow> positions(UUID publicationId) {
		return jdbc.query("""
				select id, role_id, quantity, occupied, requirements
				from buddyup.spot_publication_position
				where publication_id = ? and display_order is not null
				order by display_order
				""", (row, index) -> new PublicationPositionRow(row.getObject("id", UUID.class),
				row.getObject("role_id", UUID.class), row.getInt("quantity"), row.getInt("occupied"),
				json.readValue(row.getString("requirements"), PositionRequirements.class)), publicationId);
	}

	void savePosition(UUID publicationId, PublicationPositionRow position, int order) {
		jdbc.update("""
				insert into buddyup.spot_publication_position
				    (id, publication_id, role_id, quantity, occupied, requirements, display_order)
				values (?, ?, ?, ?, ?, ?::jsonb, ?)
				on conflict (id) do update set quantity = excluded.quantity, requirements = excluded.requirements,
				    display_order = excluded.display_order
				""", position.id(), publicationId, position.roleId(), position.quantity(), position.occupied(),
				json.writeValueAsString(position.requirements()), order);
	}

	void retirePosition(UUID positionId) {
		jdbc.update("update buddyup.spot_publication_position set display_order = null where id = ?", positionId);
	}

	void revise(UUID publicationId) {
		jdbc.update("update buddyup.spot_publication set revision = revision + 1 where id = ?", publicationId);
	}

	void occupyPosition(UUID publicationId, UUID positionId, OffsetDateTime now) {
		int updated = jdbc.update("""
				update buddyup.spot_publication_position set occupied = occupied + 1
				where publication_id = ? and id = ? and display_order is not null and occupied < quantity
				""", publicationId, positionId);
		if (updated != 1) throw new IllegalStateException("Open position required");
		var status = jdbc.queryForObject("""
				update buddyup.spot_publication publication set revision = revision + 1,
				    status = case when exists (
				        select 1 from buddyup.spot_publication_position position
				        where position.publication_id = publication.id and position.display_order is not null
				          and position.occupied < position.quantity
				    ) then 'OPEN' else 'FULL' end
				where id = ? returning status
				""", String.class, publicationId);
		if ("FULL".equals(status)) {
			jdbc.update("""
					update buddyup.spot_application set status = 'CLOSED', close_reason = 'SLOT_FILLED', closed_at = ?
					where publication_id = ? and status in ('PENDING', 'RECONFIRMATION_REQUIRED')
					""", now, publicationId);
		}
	}

	void close(UUID publicationId) {
		jdbc.update("""
				update buddyup.spot_publication set status = 'CLOSED', close_reason = 'AUTHOR_CLOSED', revision = revision + 1
				where id = ?
				""", publicationId);
	}

	List<PendingApplication> pendingApplications(UUID publicationId) {
		return jdbc.query("""
				select application.id, application.applicant_id,
				    coalesce(array_agg(option.position_id) filter (where option.position_id is not null), '{}') as positions
				from buddyup.spot_application application
				left join buddyup.spot_application_position option on option.application_id = application.id
				where application.publication_id = ? and application.status = 'PENDING'
				group by application.id
				""", (row, index) -> new PendingApplication(row.getObject("id", UUID.class),
				row.getObject("applicant_id", UUID.class), Set.of((UUID[]) row.getArray("positions").getArray())),
				publicationId);
	}

	void closeIncompatibleApplication(UUID id, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_application set status = 'CLOSED', close_reason = 'REQUIREMENTS_CHANGED', closed_at = ?
				where id = ? and status = 'PENDING'
				""", now, id);
	}

	void closePendingApplications(UUID publicationId, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_application set status = 'CLOSED', close_reason = 'PUBLICATION_CLOSED', closed_at = ?
				where publication_id = ? and status in ('PENDING', 'RECONFIRMATION_REQUIRED')
				""", now, publicationId);
	}

	private PublicationRow publication(ResultSet row, int index) throws SQLException {
		return new PublicationRow(row.getObject("id", UUID.class), row.getObject("owner_id", UUID.class),
				row.getObject("game_id", UUID.class), row.getObject("mode_id", UUID.class),
				PublicationStatus.valueOf(row.getString("status")), row.getString("close_reason"), row.getLong("revision"),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class));
	}
}
