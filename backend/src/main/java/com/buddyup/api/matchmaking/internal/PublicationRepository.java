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
class PublicationRepository {
	private static final String SELECT_PUBLICATION = """
			select id, owner_id, md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid as game_id,
			       md5(jsonb_build_array('game_modes', source_catalog, mode_id)::text)::uuid as mode_id,
			       status, close_reason, revision, created_at, expires_at, moderation_visibility
			from %s_publication where id = ?
			""";

	private final JdbcTemplate jdbc;
	private final ObjectMapper json;

	PublicationRepository(JdbcTemplate jdbc, ObjectMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	void expirePrevious(PublicationKind kind, UUID ownerId, Mode mode, OffsetDateTime now) {
		expireOpen(kind, "owner_id = ? and source_catalog = ? and game_id = ? and expires_at <= ?",
				ownerId, mode.sourceCatalog(), mode.rawGameId(), now);
	}

	void expire(PublicationKind kind, UUID id, long cycle, OffsetDateTime now) {
		expireOpen(kind, "id = ? and lifecycle_cycle = ? and expires_at <= ?", id, cycle, now);
	}

	void expire(PublicationRow publication, OffsetDateTime now) {
		expireOpen(publication.kind(), "id = ? and expires_at <= ?", publication.id(), now);
	}

	private void expireOpen(PublicationKind kind, String filter, Object... parameters) {
		jdbc.update("""
				with expired as (
				    update %1$s_publication set status = 'EXPIRED', revision = revision + 1, finished_at = expires_at
				    where status = 'OPEN' and %2$s returning id, expires_at
				), pending_applications as (
				    select a.id, expired.expires_at from %1$s_application a
				    join expired on a.publication_id = expired.id
				    where a.status in ('PENDING', 'RECONFIRMATION_REQUIRED')
				    order by a.id for update of a
				), expired_applications as (
				    update %1$s_application application
				    set status = 'EXPIRED', expires_at = least(application.expires_at, pending_applications.expires_at)
				    from pending_applications where application.id = pending_applications.id
				), pending_invitations as (
				    select i.id, expired.expires_at from %1$s_invitation i
				    join expired on i.publication_id = expired.id where i.status = 'PENDING'
				    order by i.id for update of i
				)
				update %1$s_invitation invitation
				set status = case when invitation.expires_at > pending_invitations.expires_at then 'CLOSED' else 'EXPIRED' end,
				    close_reason = case when invitation.expires_at > pending_invitations.expires_at then 'PUBLICATION_CLOSED' end,
				    closed_at = case when invitation.expires_at > pending_invitations.expires_at then pending_invitations.expires_at end
				from pending_invitations where invitation.id = pending_invitations.id
				""".formatted(prefix(kind), filter), parameters);
	}

	boolean insert(PublicationKind kind, UUID id, UUID ownerId, Mode mode, OffsetDateTime createdAt, OffsetDateTime expiresAt) {
		return jdbc.update("""
				insert into %s_publication
				    (id, owner_id, source_catalog, game_id, mode_id, status, revision, created_at, expires_at)
				values (?, ?, ?, ?, ?, 'OPEN', 1, ?, ?)
				on conflict (owner_id, source_catalog, game_id) where status = 'OPEN' do nothing
				""".formatted(prefix(kind)), id, ownerId, mode.sourceCatalog(), mode.rawGameId(), mode.rawModeId(), createdAt,
				expiresAt) == 1;
	}

	PublicationRow find(PublicationKind kind, UUID id, boolean lock) {
		return jdbc.query(SELECT_PUBLICATION.formatted(prefix(kind)) + (lock ? "for update" : ""),
				(row, index) -> publication(kind, row), id)
				.stream().findFirst().orElse(null);
	}

	List<PublicationPositionRow> positions(PublicationRow publication) {
		return jdbc.query("""
				select id, role_id, quantity, occupied, requirements
				from %s_publication_position
				where publication_id = ? and display_order is not null
				order by display_order
				""".formatted(prefix(publication.kind())), (row, index) -> new PublicationPositionRow(row.getObject("id", UUID.class),
				row.getObject("role_id", UUID.class), row.getInt("quantity"), row.getInt("occupied"),
				json.readValue(row.getString("requirements"), PositionRequirements.class)), publication.id());
	}

	void savePosition(PublicationKind kind, UUID publicationId, PublicationPositionRow position, int order) {
		jdbc.update("""
				insert into %s_publication_position
				    (id, publication_id, role_id, quantity, occupied, requirements, display_order)
				values (?, ?, ?, ?, ?, ?::jsonb, ?)
				on conflict (id) do update set quantity = excluded.quantity, requirements = excluded.requirements,
				    display_order = excluded.display_order
				""".formatted(prefix(kind)), position.id(), publicationId, position.roleId(), position.quantity(), position.occupied(),
				json.writeValueAsString(position.requirements()), order);
	}

	void retirePosition(PublicationKind kind, UUID positionId) {
		jdbc.update("update %s_publication_position set display_order = null where id = ?".formatted(prefix(kind)), positionId);
	}

	void revise(PublicationRow publication) {
		jdbc.update("update %s_publication set revision = revision + 1 where id = ?".formatted(prefix(publication.kind())),
				publication.id());
	}

	void occupyPosition(PublicationRow publication, UUID positionId, OffsetDateTime now) {
		String prefix = prefix(publication.kind());
		int updated = jdbc.update("""
				update %s_publication_position set occupied = occupied + 1
				where publication_id = ? and id = ? and display_order is not null and occupied < quantity
				""".formatted(prefix), publication.id(), positionId);
		if (updated != 1) throw new IllegalStateException("Open position required");
		var status = jdbc.queryForObject("""
				with remaining as (
				    select exists (
				        select 1 from %1$s_publication_position position
				        where position.publication_id = ? and position.display_order is not null
				          and position.occupied < position.quantity
				    ) as has_open_position
				)
				update %1$s_publication publication set revision = revision + 1,
				    status = case when remaining.has_open_position then 'OPEN' else 'FULL' end,
				    finished_at = case when remaining.has_open_position then null else ?::timestamptz end
				from remaining where publication.id = ? returning status
				""".formatted(prefix), String.class, publication.id(), now, publication.id());
		if ("FULL".equals(status)) {
			jdbc.update("""
					update %s_application set status = 'CLOSED', close_reason = 'SLOT_FILLED', closed_at = ?
					where publication_id = ? and status in ('PENDING', 'RECONFIRMATION_REQUIRED')
					""".formatted(prefix), now, publication.id());
		}
	}

	void close(PublicationRow publication, OffsetDateTime now) {
		jdbc.update("""
				update %s_publication set status = 'CLOSED', close_reason = 'AUTHOR_CLOSED', revision = revision + 1, finished_at = ?
				where id = ?
				""".formatted(prefix(publication.kind())), now, publication.id());
	}

	void withdraw(PublicationRow publication, PublicationVisibility visibility, OffsetDateTime now) {
		String reason = visibility == PublicationVisibility.REMOVED ? "MODERATION_REMOVED" : "MODERATION_HIDDEN";
		jdbc.update("""
				update %s_publication set moderation_visibility = ?, revision = revision + 1,
				    close_reason = case when status in ('OPEN', 'FULL') then ? else close_reason end,
				    finished_at = case when status in ('OPEN', 'FULL') then ? else finished_at end,
				    status = case when status in ('OPEN', 'FULL') then 'CLOSED' else status end
				where id = ?
				""".formatted(prefix(publication.kind())), visibility.name(), reason, now, publication.id());
	}

	List<PendingApplication> pendingApplications(PublicationRow publication) {
		return jdbc.query("""
				select application.id, application.applicant_id,
				    coalesce(array_agg(option.position_id) filter (where option.position_id is not null), '{}') as positions
				from %1$s_application application
				left join %1$s_application_position option on option.application_id = application.id
				where application.publication_id = ? and application.status in ('PENDING', 'RECONFIRMATION_REQUIRED')
				group by application.id
				""".formatted(prefix(publication.kind())), (row, index) -> new PendingApplication(row.getObject("id", UUID.class),
				row.getObject("applicant_id", UUID.class), Set.of((UUID[]) row.getArray("positions").getArray())),
				publication.id());
	}

	void closeIncompatibleApplication(PublicationKind kind, UUID id, OffsetDateTime now) {
		jdbc.update("""
				update %s_application set status = 'CLOSED', close_reason = 'REQUIREMENTS_CHANGED', closed_at = ?
				where id = ? and status in ('PENDING', 'RECONFIRMATION_REQUIRED')
				""".formatted(prefix(kind)), now, id);
	}

	void closePendingApplications(PublicationRow publication, OffsetDateTime now) {
		jdbc.update("""
				update %s_application set status = 'CLOSED', close_reason = 'PUBLICATION_CLOSED', closed_at = ?
				where publication_id = ? and status in ('PENDING', 'RECONFIRMATION_REQUIRED')
				""".formatted(prefix(publication.kind())), now, publication.id());
	}

	boolean hasOpenPublication(PublicationKind kind, UUID owner, Mode mode) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (
				    select 1 from %s_publication
				    where owner_id = ? and source_catalog = ? and game_id = ? and status = 'OPEN'
				)
				""".formatted(prefix(kind)), Boolean.class, owner, mode.sourceCatalog(), mode.rawGameId()));
	}

	long reopen(PublicationRow publication, OffsetDateTime expiresAt) {
		return jdbc.queryForObject("""
				update %s_publication set status = 'OPEN', close_reason = null, expires_at = ?, revision = ?,
				    finished_at = null, lifecycle_cycle = lifecycle_cycle + 1
				where id = ? returning lifecycle_cycle
				""".formatted(prefix(publication.kind())), Long.class, expiresAt, publication.revision() + 1, publication.id());
	}

	long renew(PublicationRow publication, OffsetDateTime expiresAt) {
		var prefix = prefix(publication.kind());
		var cycle = jdbc.queryForObject("""
				update %s_publication set expires_at = ?, revision = revision + 1, lifecycle_cycle = lifecycle_cycle + 1
				where id = ? returning lifecycle_cycle
				""".formatted(prefix), Long.class, expiresAt, publication.id());
		jdbc.update("""
				update %s_application set expires_at = ?
				where publication_id = ? and status = 'PENDING' and expires_at = ?
				""".formatted(prefix), expiresAt, publication.id(), publication.expiresAt());
		return cycle;
	}

	void releasePosition(PublicationRow publication, UUID positionId) {
		int updated = jdbc.update("""
				update %s_publication_position set occupied = occupied - 1
				where publication_id = ? and id = ? and occupied > 0
				""".formatted(prefix(publication.kind())), publication.id(), positionId);
		if (updated != 1) throw new IllegalStateException("Occupied position required");
	}

	void markExpired(PublicationRow publication, OffsetDateTime now) {
		jdbc.update("""
				update %s_publication set status = 'EXPIRED', revision = ?, finished_at = least(expires_at, ?)
				where id = ?
				""".formatted(prefix(publication.kind())), publication.revision() + 1, now, publication.id());
	}

	private String prefix(PublicationKind kind) {
		return switch (kind) {
			case SPOT_GROUP -> "buddyup.spot";
			case RECURRING_RECRUITMENT -> "buddyup.recruitment";
		};
	}

	private PublicationRow publication(PublicationKind kind, ResultSet row) throws SQLException {
		return new PublicationRow(row.getObject("id", UUID.class), kind, row.getObject("owner_id", UUID.class),
				row.getObject("game_id", UUID.class), row.getObject("mode_id", UUID.class),
				PublicationStatus.valueOf(row.getString("status")), row.getString("close_reason"), row.getLong("revision"),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class),
				PublicationVisibility.valueOf(row.getString("moderation_visibility")));
	}
}
