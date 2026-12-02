package com.buddyup.api.notifications.internal;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

enum NoticeKind {
	INVITATION_RECEIVED, PARTICIPANT_REMOVED, APPLICATION_RECONFIRMATION_REQUIRED,
	PUBLICATION_EXPIRING, AVAILABILITY_EXPIRING, COMPLIMENT_REMINDER, FRIEND_ACTIVITY_OPENED, MODERATION_CASE_UPDATED
}

enum NotificationRepresentation { STANDARD, ACTIVITIES, CURRENT }

record NoticeVisibility(boolean friendActivities, boolean moderationCases) {
	boolean includes(NoticeKind kind) {
		return switch (kind) {
			case FRIEND_ACTIVITY_OPENED -> friendActivities;
			case MODERATION_CASE_UPDATED -> moderationCases;
			default -> true;
		};
	}
}

record NoticeItem(UUID id, NoticeKind kind, UUID interactionId, UUID publicationId, UUID availabilityId,
		OffsetDateTime createdAt, OffsetDateTime actionableUntil, OffsetDateTime readAt,
		@JsonInclude(JsonInclude.Include.NON_NULL) UUID noShowCaseId) {
	NoticeItem(UUID id, NoticeKind kind, UUID interactionId, UUID publicationId, UUID availabilityId,
			OffsetDateTime createdAt, OffsetDateTime actionableUntil, OffsetDateTime readAt) {
		this(id, kind, interactionId, publicationId, availabilityId, createdAt, actionableUntil, readAt, null);
	}

	OffsetDateTime deliveryDeadline() {
		return actionableUntil == null ? createdAt.plusDays(1) : actionableUntil;
	}
}

record NoticePage(List<NoticeItem> items, String nextCursor) {}

record StoredNotice(UUID accountId, NoticeItem item, OffsetDateTime emailSentAt) {}

record NoticePreference(NoticeKind kind, boolean pushEnabled, boolean emailEnabled) {
	static NoticePreference defaults(NoticeKind kind) {
		return new NoticePreference(kind, kind != NoticeKind.FRIEND_ACTIVITY_OPENED && kind != NoticeKind.MODERATION_CASE_UPDATED, false);
	}
}

record UpdateNoticePreference(@NotNull Boolean pushEnabled, @NotNull Boolean emailEnabled) {}

record RegisterPushDevice(@NotNull @Size(min = 17, max = 256)
		@Pattern(regexp = "(?:Expo|Exponent)PushToken\\[[A-Za-z0-9_-]+\\]") String token) {}

record PushDevice(UUID id) {}

record DeviceRegistration(UUID id, UUID sessionId, String token) {}

enum PushState { PENDING, TICKETED, DELIVERED, FAILED, CANCELLED }

record PushDelivery(UUID noticeId, UUID deviceId, UUID sessionId, PushState state, String ticketId) {}

record NoticeCursor(OffsetDateTime createdAt, UUID id) {
	static NoticeCursor decode(String raw) {
		if (raw == null) return null;
		if (raw.isBlank() || raw.length() > 160) throw NotificationFailure.invalid();
		try {
			String[] fields = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
			if (fields.length != 2) throw NotificationFailure.invalid();
			return new NoticeCursor(OffsetDateTime.parse(fields[0]), UUID.fromString(fields[1]));
		} catch (IllegalArgumentException | DateTimeParseException invalid) {
			throw NotificationFailure.invalid();
		}
	}

	static String encode(NoticeItem item) {
		var cursor = item.createdAt() + "|" + item.id();
		return Base64.getUrlEncoder().withoutPadding().encodeToString(cursor.getBytes(StandardCharsets.UTF_8));
	}
}
