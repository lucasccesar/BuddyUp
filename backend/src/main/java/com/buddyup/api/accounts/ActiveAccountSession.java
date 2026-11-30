package com.buddyup.api.accounts;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

public interface ActiveAccountSession {
	UUID activeAccount(HttpServletRequest request, boolean command);
}
