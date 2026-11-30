package com.buddyup.api.testing;

import org.testcontainers.postgresql.PostgreSQLContainer;

public final class PostgresTestContainer {
	private PostgresTestContainer() {}

	public static PostgreSQLContainer create() {
		return new PostgreSQLContainer("postgres:17-alpine");
	}
}
