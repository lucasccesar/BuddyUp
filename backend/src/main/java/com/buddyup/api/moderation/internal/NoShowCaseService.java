package com.buddyup.api.moderation.internal;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.accounts.StaffAuthorization;
import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.chat.ChatEvidence;
import com.buddyup.api.chat.ChatEvidence.MessageSnapshot;
import com.buddyup.api.matchmaking.MatchmakingConnections;
import com.buddyup.api.matchmaking.MatchmakingConnections.Connection;
import com.buddyup.api.moderation.NoShowNoticeRequested;
import com.buddyup.api.moderation.NoShowNoticeRequested.Phase;

@Service
class NoShowCaseService {
	private static final ZoneId TRIAGE_ZONE = ZoneId.of("America/Sao_Paulo");
	private static final int TRIAGE_BUSINESS_DAYS = 5;
	private static final int CONTEST_DAYS = 7;

	private final NoShowCaseRepository cases;
	private final MatchmakingConnections connections;
	private final ChatEvidence chat;
	private final ActivePlayers accounts;
	private final StaffAuthorization staff;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	NoShowCaseService(NoShowCaseRepository cases, MatchmakingConnections connections, ChatEvidence chat,
			ActivePlayers accounts, StaffAuthorization staff, ApplicationEventPublisher events, Clock clock) {
		this.cases = cases;
		this.connections = connections;
		this.chat = chat;
		this.accounts = accounts;
		this.staff = staff;
		this.events = events;
		this.clock = clock;
	}

	@Transactional
	NoShowCaseView createNoShowCase(UUID reporter, CreateNoShowCase request) {
		var reference = connection(reporter, request.interactionId());
		UUID reported = reference.otherParticipant(reporter);
		var active = accounts.lockActivePlayers(reporter, reported);
		if (!active.contains(reporter)) throw sessionRevoked();
		if (!active.contains(reported)) throw unavailableInteraction();
		var current = connection(reporter, request.interactionId());
		var now = now();
		var missedAt = request.missedAt().truncatedTo(ChronoUnit.MICROS);
		if (!current.accepted() || current.acceptedAt() == null) throw conflict("NO_SHOW_INTERACTION_INELIGIBLE");
		if (missedAt.isBefore(current.acceptedAt()) || missedAt.isAfter(now)) throw ModerationFailure.invalid();
		capture(reporter, current.id(), request.message());
		var item = new NoShowCaseView(UUID.randomUUID(), current.id(), current.gameId(), reporter, reported,
				current.acceptedAt(), missedAt, now, now.plusDays(CONTEST_DAYS), triageDeadline(now),
				NoShowStatus.OPEN, null, null, null);
		if (!cases.insert(item, request.reason().strip(), request.message())) throw conflict("NO_SHOW_ALREADY_REPORTED");
		events.publishEvent(new NoShowNoticeRequested(reported, item.id(), Phase.OPENED, now, item.contestUntil()));
		return item;
	}

	@Transactional(readOnly = true)
	NoShowPage listNoShowCases(UUID actor, String cursor, int limit) {
		return page(cases.list(actor, null, ReportCursor.decode(cursor), fetch(limit)), limit);
	}

	@Transactional(readOnly = true)
	NoShowCaseDetail getNoShowCase(UUID actor, UUID id) {
		var row = participantCase(actor, id, false);
		var item = row.view();
		return new NoShowCaseDetail(item, row.reportReason(), item.reportedPlayerId().equals(actor) ? row.contestReason() : null);
	}

	@Transactional
	NoShowCaseView contestNoShowCase(UUID actor, UUID id, ContestNoShowCase request) {
		var reference = participantCase(actor, id, false).view();
		if (!reference.reportedPlayerId().equals(actor)) throw forbidden();
		if (!accounts.lockActivePlayers(actor, reference.reporterId()).contains(actor)) throw sessionRevoked();
		var item = participantCase(actor, id, true).view();
		requireOpen(item);
		var now = now();
		if (!now.isBefore(item.contestUntil())) throw conflict("NO_SHOW_CONTEST_EXPIRED");
		if (item.contestedAt() != null) throw conflict("NO_SHOW_STATE_CONFLICT");
		capture(actor, item.interactionId(), request.message());
		return cases.recordContest(id, request, now);
	}

	@Transactional(readOnly = true)
	NoShowPage listModerationQueue(UUID actor, NoShowStatus status, String cursor, int limit) {
		staff.requirePermission(actor, StaffRole.MODERATION);
		return page(cases.list(null, status, ReportCursor.decode(cursor), fetch(limit)), limit);
	}

	@Transactional
	NoShowEvidence accessNoShowEvidence(UUID actor, UUID id, String reason) {
		var row = moderationCase(actor, id);
		var item = row.view();
		var report = evidence(item.reporterId(), item.interactionId(), row.reportMessage());
		var contest = evidence(item.reportedPlayerId(), item.interactionId(), row.contestMessage());
		cases.auditEvidenceAccess(id, actor, now(), reason.strip());
		return new NoShowEvidence(item, row.reportReason(), report, row.contestReason(), contest, row.triagedBy(),
				row.triageReason(), row.decidedBy(), row.decisionReason());
	}

	@Transactional
	NoShowCaseView triageNoShowCase(UUID actor, UUID id, String reason) {
		var item = moderationCase(actor, id).view();
		requireOpen(item);
		if (item.triagedAt() != null) throw conflict("NO_SHOW_STATE_CONFLICT");
		return cases.recordTriage(id, actor, reason.strip(), now());
	}

	@Transactional
	NoShowCaseView decideNoShowCase(UUID actor, UUID id, DecideNoShowCase request) {
		var item = moderationCase(actor, id).view();
		requireOpen(item);
		var now = now();
		if (item.triagedAt() == null || (item.contestedAt() == null && now.isBefore(item.contestUntil()))) {
			throw conflict("NO_SHOW_STATE_CONFLICT");
		}
		var result = cases.recordDecision(id, actor, request, now);
		for (var player : accounts.activePlayers(Set.of(item.reporterId(), item.reportedPlayerId()))) {
			events.publishEvent(new NoShowNoticeRequested(player, id, Phase.DECIDED, now, null));
		}
		return result;
	}

	@Transactional(readOnly = true)
	ConfirmedNoShowCount getConfirmedNoShows(UUID actor, UUID player) {
		staff.requirePermission(actor, StaffRole.MODERATION);
		return new ConfirmedNoShowCount(player, cases.countConfirmed(player));
	}

	private NoShowCaseRow moderationCase(UUID actor, UUID id) {
		if (!accounts.lockActivePlayers(actor, actor).contains(actor)) throw sessionRevoked();
		staff.requirePermission(actor, StaffRole.MODERATION);
		var row = cases.find(id, true);
		if (row == null) throw notFound();
		if (row.view().involves(actor)) throw forbidden();
		return row;
	}

	private NoShowCaseRow participantCase(UUID player, UUID id, boolean lock) {
		var row = cases.find(id, lock);
		if (row == null || !row.view().involves(player)) throw notFound();
		return row;
	}

	private Connection connection(UUID reporter, UUID interaction) {
		return connections.findConnection(interaction).filter(connection -> connection.includes(reporter))
				.orElseThrow(NoShowCaseService::unavailableInteraction);
	}

	private void capture(UUID player, UUID interaction, NoShowMessage message) {
		if (message == null) return;
		try {
			chat.preserve(player, interaction, message.messageId(), message.revision());
		} catch (ChatEvidence.RevisionUnavailable failure) {
			throw ModerationFailure.revisionUnavailable();
		} catch (ChatEvidence.MessageUnavailable failure) {
			throw ModerationFailure.targetNotFound();
		}
	}

	private MessageSnapshot evidence(UUID player, UUID interaction, NoShowMessage message) {
		return message == null ? null : chat.findPreserved(player, interaction, message.messageId(), message.revision())
				.orElseThrow();
	}

	private void requireOpen(NoShowCaseView item) {
		if (item.status() != NoShowStatus.OPEN) throw conflict("NO_SHOW_STATE_CONFLICT");
	}

	private int fetch(int limit) {
		if (limit < 1 || limit > 100) throw ModerationFailure.invalid();
		return limit + 1;
	}

	private NoShowPage page(List<NoShowCaseView> items, int limit) {
		if (items.size() <= limit) return new NoShowPage(items, null);
		var last = items.get(limit - 1);
		return new NoShowPage(items.subList(0, limit), ReportCursor.encode(last.createdAt(), last.id()));
	}

	private OffsetDateTime triageDeadline(OffsetDateTime createdAt) {
		var due = createdAt.atZoneSameInstant(TRIAGE_ZONE);
		for (int remaining = TRIAGE_BUSINESS_DAYS; remaining > 0;) {
			due = due.plusDays(1);
			if (due.getDayOfWeek().compareTo(DayOfWeek.FRIDAY) <= 0) remaining--;
		}
		return due.toOffsetDateTime();
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}

	private static ModerationFailure notFound() {
		return new ModerationFailure(HttpStatus.NOT_FOUND, "NO_SHOW_CASE_NOT_FOUND");
	}

	private static ModerationFailure unavailableInteraction() {
		return new ModerationFailure(HttpStatus.NOT_FOUND, "INTERACTION_NOT_FOUND");
	}

	private static ModerationFailure forbidden() {
		return new ModerationFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
	}

	private static ModerationFailure sessionRevoked() {
		return new ModerationFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
	}

	private static ModerationFailure conflict(String code) {
		return new ModerationFailure(HttpStatus.CONFLICT, code);
	}
}
