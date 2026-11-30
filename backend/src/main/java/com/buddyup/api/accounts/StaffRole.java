package com.buddyup.api.accounts;

import com.fasterxml.jackson.annotation.JsonCreator;

public enum StaffRole {
	CATALOG, MODERATION, OWNER;

	@JsonCreator
	public static StaffRole fromValue(String value) {
		return valueOf(value);
	}
}
