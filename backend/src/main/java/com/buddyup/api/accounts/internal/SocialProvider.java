package com.buddyup.api.accounts.internal;

import java.util.Locale;

enum SocialProvider {
	GOOGLE, APPLE;

	static SocialProvider fromPath(String id) {
		return switch (id) {
			case "google" -> GOOGLE;
			case "apple" -> APPLE;
			default -> throw RegistrationFailure.validationFailed();
		};
	}

	String id() {
		return name().toLowerCase(Locale.ROOT);
	}
}
