package com.buddyup.api.matchmaking.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ApplicationRepository {
	private final JdbcTemplate jdbc;

	ApplicationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	boolean exists(UUID id) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (select 1 from buddyup.spot_application where id = ?)
				    or exists (select 1 from buddyup.recruitment_application where id = ?)
				""", Boolean.class, id, id));
	}

	Application find(UUID id) {
		var application = find(PublicationKind.SPOT_GROUP, id);
		return application == null ? find(PublicationKind.RECURRING_RECRUITMENT, id) : application;
	}

	Application find(PublicationKind kind, UUID id) {
		return jdbc.query("""
				select application.*,
				    array(select option.position_id from %1$s_application_position option
				         where option.application_id = application.id order by option.position_id) as position_ids
				from %1$s_application application where application.id = ?
				""".formatted(prefix(kind)), (row, index) -> application(kind, row), id).stream().findFirst().orElse(null);
	}

	boolean insert(UUID id, PublicationRow publication, UUID applicant, List<UUID> options, OffsetDateTime now) {
		var prefix = prefix(publication.kind());
		var activeStates = publication.kind() == PublicationKind.SPOT_GROUP
				? "'PENDING', 'ACCEPTED', 'RECONFIRMATION_REQUIRED'" : "'PENDING', 'ACCEPTED'";
		int inserted = jdbc.update("""
				insert into %s_application
				    (id, publication_id, applicant_id, status, created_at, expires_at)
				values (?, ?, ?, 'PENDING', ?, ?)
				on conflict (publication_id, applicant_id) where status in (%s) do nothing
				""".formatted(prefix, activeStates), id, publication.id(), applicant, now, publication.expiresAt());
		if (inserted == 0) return false;
		jdbc.batchUpdate("""
				insert into %s_application_position (publication_id, application_id, position_id)
				values (?, ?, ?)
				""".formatted(prefix), options.stream().map(positionId -> new Object[] {publication.id(), id, positionId}).toList());
		return true;
	}

	void accept(Application application, UUID position, OffsetDateTime now) {
		jdbc.update("""
				update %s_application set status = 'ACCEPTED', accepted_position_id = ?, accepted_at = ?
				where id = ? and status = 'PENDING'
				""".formatted(prefix(application.kind())), position, now, application.id());
	}

	void finish(Application application, InteractionStatus status, String reason, OffsetDateTime now) {
		jdbc.update("""
				update %s_application set status = ?, close_reason = ?, closed_at = ?
				where id = ? and status = ?
				""".formatted(prefix(application.kind())), status.name(), reason, now, application.id(), application.status().name());
	}

	void closeApplicationsForFilledSlot(PublicationKind kind, List<UUID> ids, OffsetDateTime now) {
		updateApplications("""
				update %s_application set status = 'CLOSED', close_reason = 'SLOT_FILLED', closed_at = ?
				where id = any(?) and status in ('PENDING', 'RECONFIRMATION_REQUIRED')
				""".formatted(prefix(kind)), ids, now);
	}

	List<PendingApplication> closedForFilledSlot(UUID publication, UUID owner) {
		return jdbc.query("""
				select application.id, application.applicant_id,
				    array(select option.position_id from buddyup.spot_application_position option
				          where option.application_id = application.id) as positions
				from (
				    select distinct on (prior.applicant_id) prior.id, prior.applicant_id
				    from buddyup.spot_application prior
				    where prior.publication_id = ? and prior.status = 'CLOSED' and prior.close_reason = 'SLOT_FILLED'
				      and not exists (
				        select from buddyup.social_hidden_players where viewer_id = ? and player_id = prior.applicant_id
				      )
				      and not exists (
				        select 1 from buddyup.spot_application active
				        where active.publication_id = prior.publication_id and active.applicant_id = prior.applicant_id
				          and active.status in ('PENDING', 'ACCEPTED', 'RECONFIRMATION_REQUIRED')
				      )
				    order by prior.applicant_id, prior.created_at desc, prior.id desc
				) application
				""", (row, index) -> new PendingApplication(row.getObject("id", UUID.class),
				row.getObject("applicant_id", UUID.class), Set.of((UUID[]) row.getArray("positions").getArray())), publication, owner);
	}

	void requireReconfirmation(List<UUID> ids, OffsetDateTime expiresAt) {
		updateApplications("""
				update buddyup.spot_application set status = 'RECONFIRMATION_REQUIRED', expires_at = ?, close_reason = null
				where id = any(?) and status = 'CLOSED' and close_reason = 'SLOT_FILLED'
				""", ids, expiresAt);
	}

	void reconfirm(UUID id) {
		jdbc.update("""
				update buddyup.spot_application set status = 'PENDING', closed_at = null
				where id = ? and status = 'RECONFIRMATION_REQUIRED'
				""", id);
	}

	private void updateApplications(String sql, List<UUID> ids, OffsetDateTime time) {
		if (ids.isEmpty()) return;
		jdbc.update(connection -> {
			var statement = connection.prepareStatement(sql);
			statement.setObject(1, time);
			statement.setArray(2, connection.createArrayOf("uuid", ids.toArray()));
			return statement;
		});
	}

	private String prefix(PublicationKind kind) {
		return switch (kind) {
			case SPOT_GROUP -> "buddyup.spot";
			case RECURRING_RECRUITMENT -> "buddyup.recruitment";
		};
	}

	private Application application(PublicationKind kind, ResultSet row) throws SQLException {
		return new Application(row.getObject("id", UUID.class), kind, row.getObject("publication_id", UUID.class),
				row.getObject("applicant_id", UUID.class), List.of((UUID[]) row.getArray("position_ids").getArray()),
				InteractionStatus.valueOf(row.getString("status")), row.getString("close_reason"),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class),
				row.getObject("accepted_position_id", UUID.class), row.getObject("accepted_at", OffsetDateTime.class),
				row.getObject("closed_at", OffsetDateTime.class));
	}
}
