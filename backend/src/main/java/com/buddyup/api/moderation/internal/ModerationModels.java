package com.buddyup.api.moderation.internal;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

enum ReportTargetType {
	PROFILE, PUBLICATION, CHAT_MESSAGE;

	@JsonCreator
	public static ReportTargetType fromValue(String value) {
		return valueOf(value);
	}
}

record ReportRequest(@NotNull ReportTargetType targetType, @NotNull UUID targetId, UUID interactionId,
		@Positive @JsonDeserialize(using = ReportRevisionDeserializer.class) Long revision,
		@NotBlank @JsonDeserialize(using = ReportReasonDeserializer.class) String reason) {
	@JsonAnySetter
	void rejectUnknownField(String field, Object value) {
		throw new IllegalArgumentException("Unknown report field");
	}
}

record EvidenceAccessRequest(@NotBlank @JsonDeserialize(using = ReportReasonDeserializer.class) String reason) {
	@JsonAnySetter
	void rejectUnknownField(String field, Object value) {
		throw new IllegalArgumentException("Unknown evidence access field");
	}
}

enum ModerationActionType {
	HIDE_CONTENT, REMOVE_PUBLICATION, SUSPEND_ACCOUNT, REVIEW_AGE;

	@JsonCreator
	public static ModerationActionType fromValue(String value) {
		return valueOf(value);
	}
}

enum AgeReviewOutcome {
	ELIGIBLE, UNDERAGE, INCONCLUSIVE;

	@JsonCreator
	public static AgeReviewOutcome fromValue(String value) {
		return valueOf(value);
	}
}

record ModerationActionRequest(@NotNull UUID id, @NotNull ModerationActionType type, AgeReviewOutcome ageOutcome,
		@NotBlank @JsonDeserialize(using = ReportReasonDeserializer.class) String reason) {
	@JsonAnySetter
	void rejectUnknownField(String field, Object value) {
		throw new IllegalArgumentException("Unknown moderation action field");
	}
}

record ModerationAction(UUID id, UUID reportId, UUID actorId, UUID subjectId, ModerationActionType type,
		AgeReviewOutcome ageOutcome, String reason, boolean changed, OffsetDateTime occurredAt) {}

record ReportReceipt(UUID id, OffsetDateTime createdAt) {}

record ReportSummary(UUID id, ReportTargetType targetType, OffsetDateTime createdAt) {}

record ReportPage(List<ReportSummary> items, String nextCursor) {}

record ReportRow(UUID id, UUID reporterId, ReportTargetType targetType, UUID targetId, UUID interactionId,
		Long sourceRevision, String reason, OffsetDateTime createdAt, int evidenceSchemaVersion, JsonNode snapshot) {}

record ReportEvidence(UUID reportId, UUID reporterId, ReportTargetType targetType, UUID targetId, UUID interactionId,
		Long sourceRevision, String reportReason, OffsetDateTime reportedAt, int schemaVersion, JsonNode snapshot) {}

record ReportCursor(OffsetDateTime createdAt, UUID id) {
	static ReportCursor decode(String raw) {
		if (raw == null) return null;
		if (raw.isBlank() || raw.length() > 160) throw ModerationFailure.invalid();
		try {
			String[] parts = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
			if (parts.length != 2) throw ModerationFailure.invalid();
			return new ReportCursor(OffsetDateTime.parse(parts[0]), UUID.fromString(parts[1]));
		} catch (IllegalArgumentException | DateTimeParseException failure) {
			throw ModerationFailure.invalid();
		}
	}

	static String encode(ReportSummary report) {
		return encode(report.createdAt(), report.id());
	}

	static String encode(OffsetDateTime createdAt, UUID id) {
		String value = createdAt + "|" + id;
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
	}
}

class ReportReasonDeserializer extends ValueDeserializer<String> {
	@Override
	public String deserialize(JsonParser parser, DeserializationContext context) {
		if (!parser.hasToken(JsonToken.VALUE_STRING)) {
			return context.reportInputMismatch(String.class, "Expected a text reason");
		}
		String reason = parser.getString();
		if (reason.codePointCount(0, reason.length()) > 1000 || reason.indexOf(0) >= 0) {
			return context.reportInputMismatch(String.class, "Invalid reason");
		}
		return reason;
	}
}

class ReportRevisionDeserializer extends ValueDeserializer<Long> {
	@Override
	public Long deserialize(JsonParser parser, DeserializationContext context) {
		if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
			return context.reportInputMismatch(Long.class, "Expected an integer revision");
		}
		return parser.getLongValue();
	}
}
