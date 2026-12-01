package com.buddyup.api.notifications.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.AccountDeleted;
import com.buddyup.api.matchmaking.EncounterDeadlineReminder;
import com.buddyup.api.matchmaking.InvitationNoticeRequested;
import com.buddyup.api.matchmaking.SpotActivityNoticeRequested;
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

	NotificationRecorder(NotificationRepository notices, PushDeliveryRepository push, TaskQueue tasks,
			ObjectMapper json, Clock clock, @Value("${buddyup.notifications.push-enabled:false}") boolean pushEnabled) {
		this.notices = notices;
		this.push = push;
		this.tasks = tasks;
		this.json = json;
		this.clock = clock;
		this.pushEnabled = pushEnabled;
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

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(Notice notice) {
		var item = new NoticeItem(UUID.randomUUID(), NoticeKind.valueOf(notice.kind()), notice.interactionId(),
				notice.publicationId(), null, notice.occurredAt(), notice.actionableUntil(), null);
		store(notice.recipientId(), item, notice.publicationRevision(), null);
	}

	private void store(UUID recipient, NoticeItem item, long revision, Long cycle) {
		if (!notices.insert(recipient, item, revision, cycle)) return;
		var now = OffsetDateTime.now(clock);
		var deadline = item.deliveryDeadline();
		if (!now.isBefore(deadline)) return;
		var taskDeadline = deadline.plusMinutes(5);
		var preference = notices.preference(recipient, item.kind());
		var origin = new TaskOrigin("notification.activity", item.id());
		if (preference.emailEnabled()) {
			tasks.enqueue(NotificationTasks.EMAIL, item.id().toString(), json.createObjectNode()
					.put("noticeId", item.id().toString()), origin, taskDeadline);
		}
		if (pushEnabled && preference.pushEnabled()) {
			for (var device : push.devices(recipient, now)) {
				push.stage(item.id(), device);
				tasks.enqueue(NotificationTasks.PUSH, item.id() + ":" + device.id(), json.createObjectNode()
						.put("noticeId", item.id().toString()).put("deviceId", device.id().toString()), origin, taskDeadline);
			}
		}
	}
}
