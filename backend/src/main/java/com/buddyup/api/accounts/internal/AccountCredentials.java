package com.buddyup.api.accounts.internal;

import java.util.UUID;
import java.util.function.Supplier;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

import com.buddyup.api.accounts.ActiveAccountSession;
import com.buddyup.api.accounts.internal.AccountSessions.Channel;
import com.buddyup.api.accounts.internal.AccountSessions.Credential;

@Component
class AccountCredentials implements ActiveAccountSession {
	private static final String SESSION_COOKIE = "__Host-buddyup_session";
	private static final String CSRF_HEADER = "X-CSRF-Token";
	private final AccountSessions sessions;
	private final AccountSettings settings;

	AccountCredentials(AccountSessions sessions, AccountSettings settings) {
		this.sessions = sessions;
		this.settings = settings;
	}

	@Override
	public UUID activeAccount(HttpServletRequest request, boolean command) {
		return activeAccount(credential(request, command), command);
	}

	@Override
	public UUID activeWebAccount(HttpServletRequest request, boolean command) {
		var credential = credential(request, command);
		if (credential.channel() != Channel.WEB) throw RegistrationFailure.forbidden("ROLE_FORBIDDEN");
		return activeAccount(credential, command);
	}

	@Override
	public NativeSession activeNativeSession(HttpServletRequest request) {
		var credential = credential(request, false);
		if (credential.channel() != Channel.MOBILE) throw RegistrationFailure.forbidden("NATIVE_SESSION_REQUIRED");
		var session = sessions.lockActive(credential);
		if (!"ACTIVE".equals(session.stage())) throw RegistrationFailure.forbidden("PROFILE_REQUIRED");
		return new NativeSession(session.accountId(), session.id());
	}

	private UUID activeAccount(Credential credential, boolean command) {
		if (command) {
			var session = sessions.lockActive(credential);
			if (!"ACTIVE".equals(session.stage())) throw RegistrationFailure.forbidden("PROFILE_REQUIRED");
			return session.accountId();
		}
		var current = sessions.current(credential);
		if (!"ACTIVE".equals(current.accountStage())) throw RegistrationFailure.forbidden("PROFILE_REQUIRED");
		return current.accountId();
	}

	@Override
	public Supplier<UUID> subscriptionAccount(HttpServletRequest request) {
		Credential credential = credential(request, false);
		return () -> sessions.subscriptionAccount(credential);
	}

	Credential credential(HttpServletRequest request, boolean command) {
		String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		if (authorization != null) {
			if (origin != null) throw RegistrationFailure.forbidden("ORIGIN_FORBIDDEN");
			if (!authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
				throw RegistrationFailure.sessionRequired();
			}
			return new Credential(authorization.substring(7), Channel.MOBILE);
		}
		Cookie[] cookies = request.getCookies();
		if (cookies != null) {
			for (Cookie cookie : cookies) {
				if (SESSION_COOKIE.equals(cookie.getName())) {
					if (command && !settings.trusts(origin)) {
						throw RegistrationFailure.forbidden("ORIGIN_FORBIDDEN");
					}
					if (command && !sessions.matchesCsrf(cookie.getValue(), request.getHeader(CSRF_HEADER))) {
						throw RegistrationFailure.forbidden("CSRF_INVALID");
					}
					return new Credential(cookie.getValue(), Channel.WEB);
				}
			}
		}
		throw RegistrationFailure.sessionRequired();
	}

	Channel loginChannel(HttpServletRequest request) {
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		if (origin == null) return Channel.MOBILE;
		if (!settings.trusts(origin)) throw RegistrationFailure.forbidden("ORIGIN_FORBIDDEN");
		return Channel.WEB;
	}

	void requireLoginChannel(HttpServletRequest request, Channel declared) {
		if (loginChannel(request) != declared) throw RegistrationFailure.forbidden("ORIGIN_FORBIDDEN");
	}
}
