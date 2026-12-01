package com.buddyup.api.moderation.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.ObjectMapper;

@Repository
class ModerationRepository {
	private final JdbcTemplate jdbc;
	private final ObjectMapper json;

	ModerationRepository(JdbcTemplate jdbc, ObjectMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	void insert(ReportRow report) {
		jdbc.update("""
				insert into buddyup.moderation_report
				    (id, reporter_id, target_type, target_id, interaction_id, source_revision, reason, created_at,
				        evidence_schema_version, evidence_snapshot)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))
				""", report.id(), report.reporterId(), report.targetType().name(), report.targetId(), report.interactionId(),
				report.sourceRevision(), report.reason(), report.createdAt(), report.evidenceSchemaVersion(),
				report.snapshot() == null ? null : json.writeValueAsString(report.snapshot()));
	}

	List<ReportSummary> list(ReportCursor cursor, int limit) {
		if (cursor == null) {
			return jdbc.query("""
					select id, target_type, created_at from buddyup.moderation_report
					order by created_at desc, id desc limit ?
					""", this::summary, limit);
		}
		return jdbc.query("""
				select id, target_type, created_at from buddyup.moderation_report
				where (created_at, id) < (?, ?) order by created_at desc, id desc limit ?
				""", this::summary, cursor.createdAt(), cursor.id(), limit);
	}

	ReportRow lockReport(UUID id) {
		return report(id, true);
	}

	ReportRow findReport(UUID id) {
		return report(id, false);
	}

	private ReportRow report(UUID id, boolean lock) {
		return jdbc.query("""
				select reporter_id, target_type, target_id, interaction_id, source_revision, reason, created_at,
				    evidence_schema_version, evidence_snapshot
				from buddyup.moderation_report where id = ?
				""" + (lock ? "for key share" : ""), (row, index) -> {
			String snapshot = row.getString("evidence_snapshot");
			return new ReportRow(id, row.getObject("reporter_id", UUID.class),
					ReportTargetType.valueOf(row.getString("target_type")), row.getObject("target_id", UUID.class),
					row.getObject("interaction_id", UUID.class), row.getObject("source_revision", Long.class),
					row.getString("reason"), row.getObject("created_at", OffsetDateTime.class),
					row.getInt("evidence_schema_version"), snapshot == null ? null : json.readTree(snapshot));
		}, id).stream().findFirst().orElse(null);
	}

	ModerationAction findAction(UUID reportId, UUID id) {
		return jdbc.query("""
				select actor_id, subject_id, action_type, age_outcome, reason, changed, occurred_at
				from buddyup.moderation_action where report_id = ? and id = ?
				""", (row, index) -> {
			String ageOutcome = row.getString("age_outcome");
			return new ModerationAction(id, reportId, row.getObject("actor_id", UUID.class),
					row.getObject("subject_id", UUID.class), ModerationActionType.valueOf(row.getString("action_type")),
					ageOutcome == null ? null : AgeReviewOutcome.valueOf(ageOutcome), row.getString("reason"),
					row.getBoolean("changed"), row.getObject("occurred_at", OffsetDateTime.class));
		}, reportId, id).stream().findFirst().orElse(null);
	}

	void insertAction(ModerationAction action) {
		jdbc.update("""
				insert into buddyup.moderation_action
				    (id, report_id, actor_id, subject_id, action_type, age_outcome, reason, changed, occurred_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?)
				""", action.id(), action.reportId(), action.actorId(), action.subjectId(), action.type().name(),
				action.ageOutcome() == null ? null : action.ageOutcome().name(), action.reason(), action.changed(),
				action.occurredAt());
	}

	void auditEvidenceAccess(UUID report, UUID actor, OffsetDateTime when, String reason) {
		jdbc.update("""
				insert into buddyup.moderation_evidence_access (id, report_id, actor_id, occurred_at, reason)
				values (?, ?, ?, ?, ?)
				""", UUID.randomUUID(), report, actor, when, reason);
	}

	private ReportSummary summary(ResultSet row, int index) throws SQLException {
		return new ReportSummary(row.getObject("id", UUID.class), ReportTargetType.valueOf(row.getString("target_type")),
				row.getObject("created_at", OffsetDateTime.class));
	}
}
