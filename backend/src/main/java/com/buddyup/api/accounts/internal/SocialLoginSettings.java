package com.buddyup.api.accounts.internal;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

import com.buddyup.api.accounts.internal.AccountSessions.Channel;

@ConfigurationProperties("buddyup.social")
record SocialLoginSettings(URI callbackBaseUrl, URI webReturnUrl, URI mobileReturnUrl, Client google, Client apple) {
	SocialLoginSettings {
		validate(callbackBaseUrl, false);
		validate(webReturnUrl, false);
		validate(mobileReturnUrl, true);
		if (callbackBaseUrl != null && !callbackBaseUrl.getPath().isEmpty() && !"/".equals(callbackBaseUrl.getPath())) {
			throw new IllegalArgumentException("The social callback base URL must be an origin");
		}
	}

	Client credentials(SocialProvider provider) {
		var client = provider == SocialProvider.GOOGLE ? google : apple;
		if (callbackBaseUrl == null || client == null || client.clientId() == null || client.clientId().isBlank()
				|| client.clientSecret() == null || client.clientSecret().isBlank()) {
			throw RegistrationFailure.accountAccessUnavailable();
		}
		return client;
	}

	URI returnUrl(Channel channel) {
		var destination = channel == Channel.WEB ? webReturnUrl : mobileReturnUrl;
		if (destination == null) throw RegistrationFailure.accountAccessUnavailable();
		return destination;
	}

	URI callbackUrl(SocialProvider provider) {
		return callbackBaseUrl.resolve("/v1/auth/social/" + provider.id() + "/callback");
	}

	private static void validate(URI uri, boolean allowAppScheme) {
		if (uri == null) return;
		String host = uri.getHost();
		String scheme = uri.getScheme();
		boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host);
		boolean secure = "https".equals(scheme) || ("http".equals(scheme) && loopback);
		boolean app = allowAppScheme && "buddyup".equals(scheme);
		if (host == null || !(secure || app) || uri.getRawFragment() != null || uri.getRawQuery() != null
				|| uri.getRawUserInfo() != null) {
			throw new IllegalArgumentException("Invalid social authentication URL");
		}
	}

	record Client(String clientId, String clientSecret) {}
}
