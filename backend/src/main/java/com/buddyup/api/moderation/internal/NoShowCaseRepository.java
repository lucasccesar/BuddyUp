package com.buddyup.api.moderation.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class NoShowCaseRepository {
	private static final String SUMMARY = """
			id, interaction_id, game_id, reporter_id, reported_player_id, accepted_at, missed_at, created_at,
			contest_until, triage_due_at, status, contested_at, triaged_at, decided_at
			""";

	private final JdbcTemplate jdbc;
	private final NamedParameterJdbcTemplate named;

	NoShowCaseRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
		this.jdbc = jdbc;
		this.named = named;
	}

	boolean insert(NoShowCaseView item, String reason, NoShowMessage message) {
		return jdbc.update("""
				insert into buddyup.no_show_case (
				    id, interaction_id, game_id, reporter_id, reported_player_id, accepted_at, missed_at,
				    created_at, contest_until, triage_due_at, report_reason, report_message_id, report_message_revision
				) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				on conflict on constraint uq_no_show_case_reporter_interaction do nothing
				""", item.id(), item.interactionId(), item.gameId(), item.reporterId(), item.reportedPlayerId(),
				item.acceptedAt(), item.missedAt(), item.createdAt(), item.contestUntil(), item.triageDueAt(), reason,
				message == null ? null : message.messageId(), message == null ? null : message.revision()) == 1;
	}

	NoShowCaseRow find(UUID id, boolean lock) {
		return jdbc.query("""
				select %s, report_reason, report_message_id, report_message_revision,
				    contest_reason, contest_message_id, contest_message_revision, triaged_by, triage_reason,
				    decided_by, decision_reason from buddyup.no_show_case where id = ? %s
				""".formatted(SUMMARY, lock ? "for update" : ""), (row, index) -> new NoShowCaseRow(summary(row, index),
				row.getString("report_reason"), attachment(row, "report"), row.getString("contest_reason"),
				attachment(row, "contest"), row.getObject("triaged_by", UUID.class), row.getString("triage_reason"),
				row.getObject("decided_by", UUID.class), row.getString("decision_reason")), id).stream().findFirst().orElse(null);
	}

	List<NoShowCaseView> list(UUID player, NoShowStatus status, ReportCursor cursor, int limit) {
		boolean queue = player == null;
		var parameters = new MapSqlParameterSource("limit", limit);
		String filter;
		if (queue) {
			filter = "status = :status";
			parameters.addValue("status", status.name());
		} else {
			filter = "(reporter_id = :player or reported_player_id = :player)";
			parameters.addValue("player", player);
		}
		String afterCursor = "";
		if (cursor != null) {
			afterCursor = "and (created_at, id) " + (queue ? ">" : "<") + " (:created, :id)";
			parameters.addValue("created", cursor.createdAt()).addValue("id", cursor.id());
		}
		String order = queue ? "created_at, id" : "created_at desc, id desc";
		return named.query("""
				select %s from buddyup.no_show_case where %s %s order by %s limit :limit
				""".formatted(SUMMARY, filter, afterCursor, order), parameters, this::summary);
	}

	NoShowCaseView recordContest(UUID id, ContestNoShowCase request, OffsetDateTime now) {
		var message = request.message();
		return jdbc.queryForObject("""
				update buddyup.no_show_case
				set contested_at = ?, contest_reason = ?, contest_message_id = ?, contest_message_revision = ?
				where id = ? returning %s
				""".formatted(SUMMARY), this::summary, now, request.reason().strip(),
				message == null ? null : message.messageId(), message == null ? null : message.revision(), id);
	}

	NoShowCaseView recordTriage(UUID id, UUID actor, String reason, OffsetDateTime now) {
		return jdbc.queryForObject("""
				update buddyup.no_show_case set triaged_at = ?, triaged_by = ?, triage_reason = ?
				where id = ? returning %s
				""".formatted(SUMMARY), this::summary, now, actor, reason, id);
	}

	NoShowCaseView recordDecision(UUID id, UUID actor, DecideNoShowCase request, OffsetDateTime now) {
		return jdbc.queryForObject("""
				update buddyup.no_show_case set status = ?, decided_at = ?, decided_by = ?, decision_reason = ?
				where id = ? returning %s
				""".formatted(SUMMARY), this::summary, request.outcome().name(), now, actor, request.reason().strip(), id);
	}

	long countConfirmed(UUID player) {
		return jdbc.queryForObject("""
				select count(*) from buddyup.no_show_case where reported_player_id = ? and status = 'CONFIRMED'
				""", Long.class, player);
	}

	void auditEvidenceAccess(UUID id, UUID actor, OffsetDateTime now, String reason) {
		jdbc.update("""
				insert into buddyup.no_show_evidence_access (id, case_id, actor_id, occurred_at, reason)
				values (?, ?, ?, ?, ?)
				""", UUID.randomUUID(), id, actor, now, reason);
	}

	private NoShowCaseView summary(ResultSet row, int index) throws SQLException {
		return new NoShowCaseView(row.getObject("id", UUID.class), row.getObject("interaction_id", UUID.class),
				row.getObject("game_id", UUID.class), row.getObject("reporter_id", UUID.class),
				row.getObject("reported_player_id", UUID.class), time(row, "accepted_at"), time(row, "missed_at"),
				time(row, "created_at"), time(row, "contest_until"), time(row, "triage_due_at"),
				NoShowStatus.valueOf(row.getString("status")), time(row, "contested_at"),
				time(row, "triaged_at"), time(row, "decided_at"));
	}

	private NoShowMessage attachment(ResultSet row, String prefix) throws SQLException {
		UUID id = row.getObject(prefix + "_message_id", UUID.class);
		return id == null ? null : new NoShowMessage(id, row.getObject(prefix + "_message_revision", Long.class));
	}

	private OffsetDateTime time(ResultSet row, String column) throws SQLException {
		return row.getObject(column, OffsetDateTime.class);
	}
}
