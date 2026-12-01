package com.buddyup.api.recognition.internal;

import org.springframework.http.HttpStatus;

class ComplimentFailure extends RuntimeException {
	final HttpStatus status;
	final String code;

	ComplimentFailure(HttpStatus status, String code) {
		super(code);
		this.status = status;
		this.code = code;
	}

	static ComplimentFailure invalid() {
		return new ComplimentFailure(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
	}
}
