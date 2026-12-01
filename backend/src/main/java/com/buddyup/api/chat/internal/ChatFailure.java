package com.buddyup.api.chat.internal;

import org.springframework.http.HttpStatus;

class ChatFailure extends RuntimeException {
	final HttpStatus status;
	final String code;

	ChatFailure(HttpStatus status, String code) {
		this.status = status;
		this.code = code;
	}

	static ChatFailure invalid() {
		return new ChatFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
	}

	static ChatFailure notFound() {
		return new ChatFailure(HttpStatus.NOT_FOUND, "CHAT_NOT_FOUND");
	}

	static ChatFailure conflict(String code) {
		return new ChatFailure(HttpStatus.CONFLICT, code);
	}
}
