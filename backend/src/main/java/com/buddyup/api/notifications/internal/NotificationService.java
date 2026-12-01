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

	NotificationService(NotificationRepository notices, PushDeliveryRepository push, Clock clock,
			@Value("${buddyup.notifications.friend-activity-enabled:true}") boolean friendActivityEnabled) {
		this.notices = notices;
		this.push = push;
		this.clock = clock;
		this.friendActivityEnabled = friendActivityEnabled;
	}

	@Transactional(readOnly = true)
	NoticePage list(UUID actor, boolean includeFriends, String rawCursor, int limit) {
		if (limit < 1 || limit > 100) throw NotificationFailure.invalid();
		var items = notices.list(actor, includeFriends && friendActivityEnabled, NoticeCursor.decode(rawCursor), limit + 1);
		if (items.size() <= limit) return new NoticePage(items, null);
		return new NoticePage(items.subList(0, limit), NoticeCursor.encode(items.get(limit - 1)));
	}

	@Transactional
	void markRead(UUID actor, UUID notice, boolean includeFriends) {
		if (!notices.markRead(actor, notice, includeFriends && friendActivityEnabled, OffsetDateTime.now(clock))) throw notFound();
	}

	@Transactional(readOnly = true)
	NoticeItem get(UUID actor, UUID id, boolean includeFriends) {
		var notice = notices.find(id, includeFriends && friendActivityEnabled);
		if (notice == null || !notice.accountId().equals(actor)) throw notFound();
		return notice.item();
	}

	@Transactional(readOnly = true)
	List<NoticePreference> preferences(UUID actor, boolean includeFriends) {
		var stored = notices.preferences(actor);
		return Arrays.stream(NoticeKind.values()).filter(kind -> available(kind, includeFriends))
				.map(kind -> stored.getOrDefault(kind, NoticePreference.defaults(kind))).toList();
	}

	@Transactional
	NoticePreference updatePreference(UUID actor, NoticeKind kind, UpdateNoticePreference request, boolean includeFriends) {
		if (!available(kind, includeFriends)) throw NotificationFailure.invalid();
		var preference = new NoticePreference(kind, request.pushEnabled(), request.emailEnabled());
		notices.savePreference(actor, preference);
		return preference;
	}

	private boolean available(NoticeKind kind, boolean includeFriends) {
		return kind != NoticeKind.FRIEND_ACTIVITY_OPENED || (friendActivityEnabled && includeFriends);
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
