package com.buddyup.api.moderation.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.accounts.ReportableProfiles;
import com.buddyup.api.accounts.StaffAuthorization;
import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.chat.ChatEvidence;
import com.buddyup.api.matchmaking.ReportablePublications;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class ModerationService {
	private static final int EVIDENCE_SCHEMA_VERSION = 1;
	private final ModerationRepository reports;
	private final ReportableProfiles profiles;
	private final ReportablePublications publications;
	private final ChatEvidence chat;
	private final StaffAuthorization staff;
	private final ActivePlayers accounts;
	private final ObjectMapper json;
	private final Clock clock;

	ModerationService(ModerationRepository reports, ReportableProfiles profiles, ReportablePublications publications,
			ChatEvidence chat, StaffAuthorization staff, ActivePlayers accounts, ObjectMapper json, Clock clock) {
		this.reports = reports;
		this.profiles = profiles;
		this.publications = publications;
		this.chat = chat;
		this.staff = staff;
		this.accounts = accounts;
		this.json = json;
		this.clock = clock;
	}

	@Transactional
	ReportReceipt report(UUID reporter, ReportRequest request) {
		validateTarget(request);
		String reason = request.reason().strip();
		var snapshot = capture(reporter, request);
		var id = UUID.randomUUID();
		var createdAt = now();
		reports.insert(new ReportRow(id, reporter, request.targetType(), request.targetId(), request.interactionId(),
				request.revision(), reason, createdAt, EVIDENCE_SCHEMA_VERSION, snapshot));
		return new ReportReceipt(id, createdAt);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	ReportPage list(UUID actor, String rawCursor, int limit) {
		staff.requirePermission(actor, StaffRole.MODERATION);
		if (limit < 1 || limit > 100) throw ModerationFailure.invalid();
		var items = reports.list(ReportCursor.decode(rawCursor), limit + 1);
		if (items.size() <= limit) return new ReportPage(items, null);
		return new ReportPage(items.subList(0, limit), ReportCursor.encode(items.get(limit - 1)));
	}

	@Transactional
	ReportEvidence accessEvidence(UUID actor, UUID reportId, String accessReason) {
		accounts.lockActivePlayers(actor, actor);
		staff.requirePermission(actor, StaffRole.MODERATION);
		String reason = accessReason.strip();
		var report = reports.lockReport(reportId);
		if (report == null) throw new ModerationFailure(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND");
		var snapshot = report.targetType() == ReportTargetType.CHAT_MESSAGE
				? json.valueToTree(chat.findPreserved(report.reporterId(), report.interactionId(), report.targetId(),
						report.sourceRevision()).orElseThrow())
				: report.snapshot();
		reports.auditEvidenceAccess(reportId, actor, now(), reason);
		return new ReportEvidence(reportId, report.reporterId(), report.targetType(), report.targetId(),
				report.interactionId(), report.sourceRevision(), report.reason(), report.createdAt(),
				report.evidenceSchemaVersion(), snapshot);
	}

	private void validateTarget(ReportRequest request) {
		boolean hasInteraction = request.interactionId() != null;
		boolean hasRevision = request.revision() != null;
		boolean valid = switch (request.targetType()) {
			case PROFILE -> !hasInteraction && !hasRevision;
			case PUBLICATION -> !hasInteraction && hasRevision;
			case CHAT_MESSAGE -> hasInteraction && hasRevision;
		};
		if (!valid) throw ModerationFailure.invalid();
	}

	private JsonNode capture(UUID reporter, ReportRequest request) {
		return switch (request.targetType()) {
			case PROFILE -> json.valueToTree(profiles.findReportableProfile(request.targetId())
					.orElseThrow(ModerationFailure::targetNotFound));
			case PUBLICATION -> {
				var publication = publications.findReportablePublication(reporter, request.targetId())
						.orElseThrow(ModerationFailure::targetNotFound);
				if (publication.revision() != request.revision()) throw ModerationFailure.revisionUnavailable();
				yield publication.content();
			}
			case CHAT_MESSAGE -> {
				captureMessage(reporter, request);
				yield null;
			}
		};
	}

	private void captureMessage(UUID reporter, ReportRequest request) {
		try {
			chat.preserve(reporter, request.interactionId(), request.targetId(), request.revision());
		} catch (ChatEvidence.RevisionUnavailable failure) {
			throw ModerationFailure.revisionUnavailable();
		} catch (ChatEvidence.MessageUnavailable failure) {
			throw ModerationFailure.targetNotFound();
		}
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}
}
