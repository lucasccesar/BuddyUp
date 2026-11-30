package com.buddyup.api.matchmaking.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class RecruitmentApplicationRepository {
	private final JdbcTemplate jdbc;

	RecruitmentApplicationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}
	boolean exists(UUID id) {
		return Boolean.TRUE.equals(jdbc.queryForObject("""
				select exists (select 1 from buddyup.recruitment_application where id = ?)
				""", Boolean.class, id));
	}

	RecruitmentApplication find(UUID id) {
		return jdbc.query("""
				select application.*,
				    array(select option.position_id from buddyup.recruitment_application_position option
				         where option.application_id = application.id order by option.position_id) as position_ids
				from buddyup.recruitment_application application where application.id = ?
				""", RecruitmentApplicationRepository::row, id).stream().findFirst().orElse(null);
	}

	boolean insert(UUID id, PublicationRow publication, UUID applicant, List<UUID> options, OffsetDateTime now) {
		int inserted = jdbc.update("""
				insert into buddyup.recruitment_application
				    (id, publication_id, applicant_id, status, created_at, expires_at)
				values (?, ?, ?, 'PENDING', ?, ?)
				on conflict (publication_id, applicant_id) where status in ('PENDING', 'ACCEPTED') do nothing
				""", id, publication.id(), applicant, now, publication.expiresAt());
		if (inserted == 0) return false;
		jdbc.batchUpdate("""
				insert into buddyup.recruitment_application_position (publication_id, application_id, position_id)
				values (?, ?, ?)
				""", options.stream().map(positionId -> new Object[] {publication.id(), id, positionId}).toList());
		return true;
	}

	void accept(UUID id, UUID position, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.recruitment_application set status = 'ACCEPTED', accepted_position_id = ?, accepted_at = ?
				where id = ? and status = 'PENDING'
				""", position, now, id);
	}

	void finish(UUID id, InteractionStatus status, String reason, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.recruitment_application set status = ?, close_reason = ?, closed_at = ?
				where id = ? and status = 'PENDING'
				""", status.name(), reason, now, id);
	}

	void closeApplicationsForFilledSlot(List<UUID> ids, OffsetDateTime now) {
		if (ids.isEmpty()) return;
		jdbc.update(connection -> {
			var statement = connection.prepareStatement("""
				update buddyup.recruitment_application
				set status = 'CLOSED', close_reason = 'SLOT_FILLED', closed_at = ?
				where id = any(?) and status = 'PENDING'
				""");
			statement.setObject(1, now);
			statement.setArray(2, connection.createArrayOf("uuid", ids.toArray()));
			return statement;
		});
	}

	private static RecruitmentApplication row(ResultSet row, int index) throws SQLException {
		return new RecruitmentApplication(row.getObject("id", UUID.class), row.getObject("publication_id", UUID.class),
				row.getObject("applicant_id", UUID.class), List.of((UUID[]) row.getArray("position_ids").getArray()),
				InteractionStatus.valueOf(row.getString("status")), row.getString("close_reason"),
				row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class),
				row.getObject("accepted_at", OffsetDateTime.class), row.getObject("closed_at", OffsetDateTime.class));
	}
}
