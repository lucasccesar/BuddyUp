package com.buddyup.api.notifications.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.AccountDeleted;
import com.buddyup.api.matchmaking.EncounterDeadlineReminder;
import com.buddyup.api.matchmaking.FriendActivityOpened;
import com.buddyup.api.matchmaking.InvitationNoticeRequested;
import com.buddyup.api.matchmaking.SpotActivityNoticeRequested;
import com.buddyup.api.moderation.NoShowNoticeRequested;
import com.buddyup.api.moderation.NoShowNoticeRequested.Phase;
import com.buddyup.api.notifications.ActivityNotices;
import com.buddyup.api.tasks.TaskOrigin;
import com.buddyup.api.tasks.TaskQueue;

import tools.jackson.databind.ObjectMapper;

@Service
class NotificationRecorder implements ActivityNotices {
	private final NotificationRepository notices;
	private final PushDeliveryRepository push;
	private final TaskQueue tasks;
	private final ObjectMapper json;
	private final Clock clock;
	private final boolean pushEnabled;
	private final boolean friendActivityEnabled;
	private final boolean moderationCasesEnabled;

	NotificationRecorder(NotificationRepository notices, PushDeliveryRepository push, TaskQueue tasks,
			ObjectMapper json, Clock clock, @Value("${buddyup.notifications.push-enabled:false}") boolean pushEnabled,
			@Value("${buddyup.notifications.friend-activity-enabled:true}") boolean friendActivityEnabled,
			@Value("${buddyup.notifications.moderation-cases-enabled:true}") boolean moderationCasesEnabled) {
		this.notices = notices;
		this.push = push;
		this.tasks = tasks;
		this.json = json;
		this.clock = clock;
		this.pushEnabled = pushEnabled;
		this.friendActivityEnabled = friendActivityEnabled;
		this.moderationCasesEnabled = moderationCasesEnabled;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void removeForDeletedAccount(AccountDeleted event) {
		notices.deleteAccountNotifications(event.playerId());
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordInvitation(InvitationNoticeRequested event) {
		record(new Notice(event.recipientId(), NoticeKind.INVITATION_RECEIVED.name(), event.interactionId(),
				event.publicationId(), 0, event.occurredAt(), event.actionableUntil()));
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordSpotNotice(SpotActivityNoticeRequested notice) {
		record(new Notice(notice.recipientId(), notice.kind().name(), notice.interactionId(), notice.publicationId(),
				notice.publicationRevision(), notice.occurredAt(), notice.actionableUntil()));
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordEncounterReminder(EncounterDeadlineReminder reminder) {
		var notice = new NoticeItem(UUID.randomUUID(),
				reminder.publication() ? NoticeKind.PUBLICATION_EXPIRING : NoticeKind.AVAILABILITY_EXPIRING, null,
				reminder.publication() ? reminder.resourceId() : null, reminder.publication() ? null : reminder.resourceId(),
				reminder.occurredAt(), reminder.expiresAt(), null);
		store(reminder.ownerId(), notice, 0, reminder.cycle());
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordFriendActivity(FriendActivityOpened event) {
		if (!friendActivityEnabled) return;
		scheduleDelivery(NoticeKind.FRIEND_ACTIVITY_OPENED, notices.fanOut(event), event.expiresAt());
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordNoShowUpdate(NoShowNoticeRequested event) {
		if (!moderationCasesEnabled) return;
		var item = new NoticeItem(UUID.randomUUID(), NoticeKind.MODERATION_CASE_UPDATED, null, null, null,
				event.occurredAt(), event.actionableUntil(), null, event.caseId());
		store(event.recipientId(), item, event.phase() == Phase.OPENED ? 0 : 1, null);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(Notice notice) {
		var item = new NoticeItem(UUID.randomUUID(), NoticeKind.valueOf(notice.kind()), notice.interactionId(),
				notice.publicationId(), null, notice.occurredAt(), notice.actionableUntil(), null);
		store(notice.recipientId(), item, notice.publicationRevision(), null);
	}

	private void store(UUID recipient, NoticeItem item, long revision, Long cycle) {
		if (!notices.insert(recipient, item, revision, cycle)) return;
		scheduleDelivery(item.kind(), Map.of(recipient, item.id()), item.deliveryDeadline());
	}

	private void scheduleDelivery(NoticeKind kind, Map<UUID, UUID> recipients, OffsetDateTime deadline) {
		var now = OffsetDateTime.now(clock);
		if (recipients.isEmpty() || !now.isBefore(deadline)) return;
		var taskDeadline = deadline.plusMinutes(5);
		var defaults = NoticePreference.defaults(kind);
		var preferences = notices.preferences(recipients.keySet(), kind);
		for (var entry : recipients.entrySet()) {
			if (preferences.getOrDefault(entry.getKey(), defaults).emailEnabled()) scheduleEmail(entry.getValue(), taskDeadline);
		}
		if (!pushEnabled) return;
		var pushRecipients = recipients.keySet().stream()
				.filter(recipient -> preferences.getOrDefault(recipient, defaults).pushEnabled()).collect(Collectors.toSet());
		push.devices(pushRecipients, now).forEach((recipient, devices) -> {
			var noticeId = recipients.get(recipient);
			for (var device : devices) schedulePush(noticeId, device, taskDeadline);
		});
	}

	private void scheduleEmail(UUID id, OffsetDateTime taskDeadline) {
		tasks.enqueue(NotificationTasks.EMAIL, id.toString(), json.createObjectNode().put("noticeId", id.toString()),
				new TaskOrigin("notification.activity", id), taskDeadline);
	}

	private void schedulePush(UUID id, DeviceRegistration device, OffsetDateTime taskDeadline) {
		push.stage(id, device);
		tasks.enqueue(NotificationTasks.PUSH, id + ":" + device.id(), json.createObjectNode()
				.put("noticeId", id.toString()).put("deviceId", device.id().toString()),
				new TaskOrigin("notification.activity", id), taskDeadline);
	}
}
