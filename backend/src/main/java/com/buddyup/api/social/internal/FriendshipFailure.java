package com.buddyup.api.social.internal;

import org.springframework.http.HttpStatus;

final class FriendshipFailure extends RuntimeException {
	final HttpStatus status;
	final String code;

	FriendshipFailure(HttpStatus status, String code) {
		super(code);
		this.status = status;
		this.code = code;
	}

	static FriendshipFailure invalidRequest() {
		return new FriendshipFailure(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
	}

	static FriendshipFailure notFound() {
		return new FriendshipFailure(HttpStatus.NOT_FOUND, "FRIENDSHIP_NOT_FOUND");
	}

	static FriendshipFailure recipientNotFound() {
		return new FriendshipFailure(HttpStatus.NOT_FOUND, "PROFILE_NOT_FOUND");
	}

	static FriendshipFailure forbidden() {
		return new FriendshipFailure(HttpStatus.FORBIDDEN, "FRIENDSHIP_FORBIDDEN");
	}

	static FriendshipFailure stateConflict() {
		return new FriendshipFailure(HttpStatus.CONFLICT, "FRIENDSHIP_STATE_CONFLICT");
	}
}
