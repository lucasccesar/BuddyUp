package com.buddyup.api.accounts.internal;

import org.springframework.http.HttpStatus;

class PlayerProfileFailure extends RuntimeException {
	final HttpStatus status;
	final String code;

	private PlayerProfileFailure(HttpStatus status, String code) {
		this.status = status;
		this.code = code;
	}

	static PlayerProfileFailure invalid() { return new PlayerProfileFailure(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED"); }
	static PlayerProfileFailure notFound(String code) { return new PlayerProfileFailure(HttpStatus.NOT_FOUND, code); }
	static PlayerProfileFailure conflict(String code) { return new PlayerProfileFailure(HttpStatus.CONFLICT, code); }
}
