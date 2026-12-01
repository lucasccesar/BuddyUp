package com.buddyup.api.notifications.internal;

import org.springframework.http.HttpStatus;

class NotificationFailure extends RuntimeException {
	final HttpStatus status;
	final String code;

	NotificationFailure(HttpStatus status, String code) {
		this.status = status;
		this.code = code;
	}

	static NotificationFailure invalid() {
		return new NotificationFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
	}
}
