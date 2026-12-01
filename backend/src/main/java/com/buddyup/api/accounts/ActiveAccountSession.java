package com.buddyup.api.accounts;

import java.util.UUID;
import java.util.function.Supplier;

import jakarta.servlet.http.HttpServletRequest;

public interface ActiveAccountSession {
	UUID activeAccount(HttpServletRequest request, boolean command);

	UUID activeWebAccount(HttpServletRequest request, boolean command);

	Supplier<UUID> subscriptionAccount(HttpServletRequest request);
}
