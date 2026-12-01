package com.buddyup.api.moderation.internal;

import org.springframework.http.HttpStatus;

class ModerationFailure extends RuntimeException {
	final HttpStatus status;
	final String code;

	ModerationFailure(HttpStatus status, String code) {
		this.status = status;
		this.code = code;
	}

	static ModerationFailure invalid() {
		return new ModerationFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
	}

	static ModerationFailure targetNotFound() {
		return new ModerationFailure(HttpStatus.NOT_FOUND, "REPORT_TARGET_NOT_FOUND");
	}

	static ModerationFailure revisionUnavailable() {
		return new ModerationFailure(HttpStatus.CONFLICT, "REPORT_REVISION_UNAVAILABLE");
	}
}
