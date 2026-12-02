package com.buddyup.api.notifications.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActiveAccountSession.NativeSession;

@Service
class NotificationService {
	private final NotificationRepository notices;
	private final PushDeliveryRepository push;
	private final Clock clock;
	private final boolean friendActivityEnabled;
	private final boolean moderationCasesEnabled;

	NotificationService(NotificationRepository notices, PushDeliveryRepository push, Clock clock,
			@Value("${buddyup.notifications.friend-activity-enabled:true}") boolean friendActivityEnabled,
			@Value("${buddyup.notifications.moderation-cases-enabled:true}") boolean moderationCasesEnabled) {
		this.notices = notices;
		this.push = push;
		this.clock = clock;
		this.friendActivityEnabled = friendActivityEnabled;
		this.moderationCasesEnabled = moderationCasesEnabled;
	}

	@Transactional(readOnly = true)
	NoticePage list(UUID actor, NotificationRepresentation representation, String rawCursor, int limit) {
		if (limit < 1 || limit > 100) throw NotificationFailure.invalid();
		var items = notices.list(actor, visibility(representation), NoticeCursor.decode(rawCursor), limit + 1);
		if (items.size() <= limit) return new NoticePage(items, null);
		return new NoticePage(items.subList(0, limit), NoticeCursor.encode(items.get(limit - 1)));
	}

	@Transactional
	void markRead(UUID actor, UUID notice, NotificationRepresentation representation) {
		if (!notices.markRead(actor, notice, visibility(representation), OffsetDateTime.now(clock))) throw notFound();
	}

	@Transactional(readOnly = true)
	NoticeItem get(UUID actor, UUID id, NotificationRepresentation representation) {
		var notice = notices.find(id, visibility(representation));
		if (notice == null || !notice.accountId().equals(actor)) throw notFound();
		return notice.item();
	}

	@Transactional(readOnly = true)
	List<NoticePreference> preferences(UUID actor, NotificationRepresentation representation) {
		var stored = notices.preferences(actor);
		var visibility = visibility(representation);
		return Arrays.stream(NoticeKind.values()).filter(visibility::includes)
				.map(kind -> stored.getOrDefault(kind, NoticePreference.defaults(kind))).toList();
	}

	@Transactional
	NoticePreference updatePreference(UUID actor, NoticeKind kind, UpdateNoticePreference request, NotificationRepresentation representation) {
		if (!visibility(representation).includes(kind)) throw NotificationFailure.invalid();
		var preference = new NoticePreference(kind, request.pushEnabled(), request.emailEnabled());
		notices.savePreference(actor, preference);
		return preference;
	}

	private NoticeVisibility visibility(NotificationRepresentation representation) {
		return new NoticeVisibility(friendActivityEnabled && representation != NotificationRepresentation.STANDARD,
				moderationCasesEnabled && representation == NotificationRepresentation.CURRENT);
	}

	@Transactional
	PushDevice register(NativeSession session, String token) {
		UUID device = push.register(session, token, OffsetDateTime.now(clock));
		if (device == null) throw new NotificationFailure(HttpStatus.CONFLICT, "PUSH_DEVICE_UNAVAILABLE");
		return new PushDevice(device);
	}

	@Transactional
	void unregister(NativeSession session, UUID device) {
		push.unregister(session, device, OffsetDateTime.now(clock));
	}

	private NotificationFailure notFound() {
		return new NotificationFailure(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND");
	}
}
