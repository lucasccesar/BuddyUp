package com.buddyup.api.notifications.internal;

import java.util.Locale;

import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

@Component
class NotificationMessages {
	private static final Locale PORTUGUESE = Locale.forLanguageTag("pt-BR");
	private final MessageSource messages;

	NotificationMessages(MessageSource messages) {
		this.messages = messages;
	}

	String title() { return text("title"); }

	String body(NoticeKind kind) { return text(kind.name()); }

	String emailBody(NoticeKind kind) { return body(kind) + " " + text("open-inbox"); }

	private String text(String key) {
		return messages.getMessage("notifications." + key, null, PORTUGUESE);
	}
}
