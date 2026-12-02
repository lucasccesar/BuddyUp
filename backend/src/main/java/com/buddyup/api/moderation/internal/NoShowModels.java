package com.buddyup.api.moderation.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonCreator;

import com.buddyup.api.chat.ChatEvidence.MessageSnapshot;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.annotation.JsonDeserialize;

enum NoShowStatus { OPEN, CONFIRMED, DISMISSED }

enum NoShowOutcome {
	CONFIRMED, DISMISSED;

	@JsonCreator
	public static NoShowOutcome fromValue(String value) {
		return valueOf(value);
	}
}

record NoShowMessage(@NotNull UUID messageId, @NotNull @Positive
		@JsonDeserialize(using = ReportRevisionDeserializer.class) Long revision) {}

record CreateNoShowCase(@NotNull UUID interactionId, @NotNull OffsetDateTime missedAt,
		@NotBlank @JsonDeserialize(using = ReportReasonDeserializer.class) String reason, @Valid NoShowMessage message) {}

record ContestNoShowCase(@NotBlank @JsonDeserialize(using = ReportReasonDeserializer.class) String reason,
		@Valid NoShowMessage message) {}

record DecideNoShowCase(@NotNull NoShowOutcome outcome,
		@NotBlank @JsonDeserialize(using = ReportReasonDeserializer.class) String reason) {}

record NoShowCaseView(UUID id, UUID interactionId, UUID gameId, UUID reporterId, UUID reportedPlayerId,
		OffsetDateTime acceptedAt, OffsetDateTime missedAt, OffsetDateTime createdAt,
		OffsetDateTime contestUntil, OffsetDateTime triageDueAt, NoShowStatus status, OffsetDateTime contestedAt,
		OffsetDateTime triagedAt, OffsetDateTime decidedAt) {
	boolean involves(UUID player) {
		return reporterId.equals(player) || reportedPlayerId.equals(player);
	}
}

record NoShowPage(List<NoShowCaseView> items, String nextCursor) {}

record NoShowCaseDetail(NoShowCaseView details, String reportReason, String ownContestReason) {}

record NoShowCaseRow(NoShowCaseView view, String reportReason, NoShowMessage reportMessage, String contestReason,
		NoShowMessage contestMessage, UUID triagedBy, String triageReason, UUID decidedBy, String decisionReason) {}

record NoShowEvidence(NoShowCaseView details, String reportReason, MessageSnapshot reportMessage,
		String contestReason, MessageSnapshot contestMessage, UUID triagedBy, String triageReason,
		UUID decidedBy, String decisionReason) {}

record ConfirmedNoShowCount(UUID playerId, long confirmedCount) {}
