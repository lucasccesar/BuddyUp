package com.buddyup.api.notifications.internal;

import java.io.IOException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.buddyup.api.matchmaking.InvitationDelivery;
import com.buddyup.api.tasks.TaskOrigin;
import com.buddyup.api.tasks.TaskQueue;

import tools.jackson.databind.JsonNode;

@Service
class NotificationDelivery {
	private final NotificationRepository notices;
	private final PushDeliveryRepository push;
	private final InvitationDelivery invitations;
	private final ObjectProvider<JavaMailSender> mail;
	private final ExpoPushClient expo;
	private final NotificationMessages messages;
	private final TaskQueue tasks;
	private final TransactionTemplate transaction;
	private final Clock clock;
	private final String from;
	private final boolean pushEnabled;

	NotificationDelivery(NotificationRepository notices, PushDeliveryRepository push, InvitationDelivery invitations,
			ObjectProvider<JavaMailSender> mail, ExpoPushClient expo, NotificationMessages messages,
			TaskQueue tasks, PlatformTransactionManager manager,
			Clock clock, @Value("${buddyup.registration.from:}") String from,
			@Value("${buddyup.notifications.push-enabled:false}") boolean pushEnabled) {
		this.notices = notices;
		this.push = push;
		this.invitations = invitations;
		this.mail = mail;
		this.expo = expo;
		this.messages = messages;
		this.tasks = tasks;
		this.transaction = new TransactionTemplate(manager);
		this.clock = clock;
		this.from = from;
		this.pushEnabled = pushEnabled;
	}

	void email(JsonNode payload) throws IOException {
		var notice = notices.findForDelivery(id(payload, "noticeId"), OffsetDateTime.now(clock));
		if (notice == null || notice.emailSentAt() != null
				|| !notices.preference(notice.accountId(), notice.item().kind()).emailEnabled()) return;
		String recipient = notices.verifiedEmail(notice.accountId());
		if (recipient == null || !actionable(notice)) return;
		var sender = mail.getIfAvailable();
		if (sender == null || from.isBlank()) throw new IOException("Notification mail unavailable");
		var message = new SimpleMailMessage();
		message.setFrom(from);
		message.setTo(recipient);
		message.setSubject(messages.title());
		message.setText(messages.emailBody(notice.item().kind()));
		sender.send(message);
		notices.markEmailSent(notice.item().id(), OffsetDateTime.now(clock));
	}

	void push(JsonNode payload) throws IOException, InterruptedException {
		var delivery = push.find(id(payload, "noticeId"), id(payload, "deviceId"));
		if (delivery == null || delivery.state() != PushState.PENDING) return;
		var notice = notices.findForDelivery(delivery.noticeId(), OffsetDateTime.now(clock));
		var device = notice == null ? null : push.activeDevice(notice.accountId(), delivery, OffsetDateTime.now(clock));
		if (!pushEnabled || device == null || !notices.preference(notice.accountId(), notice.item().kind()).pushEnabled()
				|| !actionable(notice)) {
			push.update(delivery, PushState.CANCELLED, null);
			return;
		}
		var result = expo.send(device.token(), notice.item().id(), messages.title(), messages.body(notice.item().kind()),
				notice.item().deliveryDeadline());
		transaction.executeWithoutResult(status -> {
			if (!push.update(delivery, result.state(), result.ticketId())) return;
			var now = OffsetDateTime.now(clock);
			if (result.unregistered()) push.disable(delivery, now);
			if (result.state() == PushState.TICKETED) {
				tasks.enqueueAt(NotificationTasks.RECEIPT, delivery.noticeId() + ":" + delivery.deviceId(), payload,
						new TaskOrigin("notification.activity", delivery.noticeId()), now.plusMinutes(15), now.plusHours(23));
			}
		});
	}

	void receipt(JsonNode payload) throws IOException, InterruptedException {
		var delivery = push.find(id(payload, "noticeId"), id(payload, "deviceId"));
		if (delivery == null || delivery.state() != PushState.TICKETED) return;
		var result = expo.receipt(delivery.ticketId());
		transaction.executeWithoutResult(status -> {
			if (push.update(delivery, result.state(), delivery.ticketId()) && result.unregistered()) {
				push.disable(delivery, OffsetDateTime.now(clock));
			}
		});
	}

	private boolean actionable(StoredNotice notice) {
		return OffsetDateTime.now(clock).isBefore(notice.item().deliveryDeadline())
				&& (notice.item().kind() != NoticeKind.INVITATION_RECEIVED
						|| invitations.canAcceptInvitation(notice.accountId(), notice.item().interactionId()));
	}

	private UUID id(JsonNode payload, String field) {
		return UUID.fromString(payload.path(field).asText());
	}
}
