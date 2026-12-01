package com.buddyup.api.moderation.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.AccountModeration;
import com.buddyup.api.accounts.StaffAuthorization;
import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.chat.ChatEvidence;
import com.buddyup.api.chat.ChatModeration;
import com.buddyup.api.matchmaking.PublicationModeration;

@Service
class ModerationActions {
	private final ModerationRepository reports;
	private final AccountModeration accounts;
	private final StaffAuthorization staff;
	private final ChatEvidence evidence;
	private final ChatModeration chat;
	private final PublicationModeration publications;
	private final Clock clock;

	ModerationActions(ModerationRepository reports, AccountModeration accounts, StaffAuthorization staff,
			ChatEvidence evidence, ChatModeration chat, PublicationModeration publications, Clock clock) {
		this.reports = reports;
		this.accounts = accounts;
		this.staff = staff;
		this.evidence = evidence;
		this.chat = chat;
		this.publications = publications;
		this.clock = clock;
	}

	@Transactional
	ModerationAction apply(UUID actor, UUID reportId, ModerationActionRequest request) {
		staff.requirePermission(actor, StaffRole.MODERATION);
		var report = reports.findReport(reportId);
		if (report == null) throw reportNotFound();
		validateAction(report, request);
		UUID subject = subject(report);
		accounts.lockForAction(actor, subject);
		if (reports.lockReport(reportId) == null) throw reportNotFound();
		String reason = request.reason().strip();
		var previous = reports.findAction(reportId, request.id());
		if (previous != null) {
			if (!actor.equals(previous.actorId()) || previous.type() != request.type()
					|| previous.ageOutcome() != request.ageOutcome() || !previous.reason().equals(reason)) {
				throw new ModerationFailure(HttpStatus.CONFLICT, "MODERATION_ACTION_ID_CONFLICT");
			}
			return previous;
		}
		var now = clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
		boolean changed = perform(actor, report, subject, request, now);
		var action = new ModerationAction(request.id(), reportId, actor, subject, request.type(), request.ageOutcome(), reason,
				changed, now);
		reports.insertAction(action);
		return action;
	}

	private boolean perform(UUID actor, ReportRow report, UUID subject, ModerationActionRequest request, OffsetDateTime now) {
		return switch (request.type()) {
			case HIDE_CONTENT -> hide(report, now);
			case REMOVE_PUBLICATION -> publications.withdrawPublication(report.targetId(), true, now);
			case SUSPEND_ACCOUNT -> accounts.suspend(actor, subject, now);
			case REVIEW_AGE -> request.ageOutcome() == AgeReviewOutcome.UNDERAGE && accounts.suspend(actor, subject, now);
		};
	}

	private boolean hide(ReportRow report, OffsetDateTime now) {
		return switch (report.targetType()) {
			case PROFILE -> accounts.hideProfile(report.targetId(), now);
			case PUBLICATION -> publications.withdrawPublication(report.targetId(), false, now);
			case CHAT_MESSAGE -> chat.hideMessage(report.interactionId(), report.targetId(), now);
		};
	}

	private UUID subject(ReportRow report) {
		return switch (report.targetType()) {
			case PROFILE -> report.targetId();
			case PUBLICATION -> UUID.fromString(report.snapshot().path("ownerId").asText());
			case CHAT_MESSAGE -> evidence.findPreserved(report.reporterId(), report.interactionId(), report.targetId(),
					report.sourceRevision()).orElseThrow().authorId();
		};
	}

	private void validateAction(ReportRow report, ModerationActionRequest request) {
		if ((request.type() == ModerationActionType.REVIEW_AGE) != (request.ageOutcome() != null)
				|| (request.type() == ModerationActionType.REMOVE_PUBLICATION && report.targetType() != ReportTargetType.PUBLICATION)) {
			throw ModerationFailure.invalid();
		}
	}

	private ModerationFailure reportNotFound() {
		return new ModerationFailure(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND");
	}
}
