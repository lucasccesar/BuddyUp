package com.buddyup.api.matchmaking.internal;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;

class PublicationFailure extends RuntimeException {
	final HttpStatus status;
	final String code;
	final Map<String, Object> current;

	PublicationFailure(HttpStatus status, String code) {
		this(status, code, null);
	}

	PublicationFailure(HttpStatus status, String code, Map<String, Object> current) {
		super(code);
		this.status = status;
		this.code = code;
		this.current = current;
	}

	static PublicationFailure incompatible() {
		return new PublicationFailure(HttpStatus.UNPROCESSABLE_CONTENT, "INCOMPATIBLE_REQUIREMENTS");
	}

	static PublicationFailure invalid() {
		return new PublicationFailure(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
	}

	static PublicationFailure conflict(PublicationRow publication) {
		return new PublicationFailure(HttpStatus.CONFLICT, "STATE_CONFLICT", Map.of(
				"publicationId", publication.id(), "status", publication.status(), "revision", publication.revision()));
	}

	static PublicationFailure slotUnavailable(PublicationRow publication, List<PublicationPositionRow> positions) {
		long open = publication.status() == PublicationStatus.OPEN
				? positions.stream().mapToLong(PublicationPositionRow::open).sum() : 0;
		return new PublicationFailure(HttpStatus.CONFLICT, "SLOT_UNAVAILABLE", Map.of("publicationId", publication.id(),
				"status", publication.status(), "revision", publication.revision(), "openSlots", open));
	}
}
