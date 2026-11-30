package com.buddyup.api.social.internal;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.UUID;

record FriendshipCursor(OffsetDateTime createdAt, UUID id) {
	static FriendshipCursor parse(String encoded) {
		if (encoded == null) return null;
		if (encoded.length() > 128) throw FriendshipFailure.invalidRequest();
		try {
			String decoded = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
			int separator = decoded.indexOf('\0');
			if (separator < 0) throw FriendshipFailure.invalidRequest();
			var createdAt = OffsetDateTime.parse(decoded.substring(0, separator));
			if (createdAt.getYear() < 1 || createdAt.getYear() > 9999) throw FriendshipFailure.invalidRequest();
			return new FriendshipCursor(createdAt, UUID.fromString(decoded.substring(separator + 1)));
		} catch (IllegalArgumentException | DateTimeParseException failure) {
			throw FriendshipFailure.invalidRequest();
		}
	}

	static String encode(Friendship last) {
		String value = last.createdAt().toString() + '\0' + last.id();
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
	}
}
