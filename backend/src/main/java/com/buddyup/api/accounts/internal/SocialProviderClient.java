package com.buddyup.api.accounts.internal;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.fasterxml.jackson.annotation.JsonProperty;

@Component
class SocialProviderClient {
	private final SocialLoginSettings settings;
	private final SocialProviderEndpoints endpoints;
	private final Map<SocialProvider, NimbusJwtDecoder> decoders;
	private final RestClient http;
	private final RegistrationSecrets secrets;
	private final Clock clock;

	SocialProviderClient(SocialLoginSettings settings, SocialProviderEndpoints endpoints, RegistrationSecrets secrets, Clock clock) {
		this.settings = settings;
		this.endpoints = endpoints;
		this.secrets = secrets;
		this.clock = clock;
		var requests = new SimpleClientHttpRequestFactory();
		requests.setConnectTimeout(Duration.ofSeconds(3));
		requests.setReadTimeout(Duration.ofSeconds(5));
		http = RestClient.builder().requestFactory(requests).build();
		var jwks = new RestTemplate(requests);
		decoders = Map.of(SocialProvider.GOOGLE, decoder(endpoints.google().keys(), jwks),
				SocialProvider.APPLE, decoder(endpoints.apple().keys(), jwks));
	}

	URI authorizationUrl(SocialProvider provider, String state, String nonce, String challenge) {
		var client = settings.credentials(provider);
		var url = UriComponentsBuilder.fromUriString(endpoints.forProvider(provider).authorization())
				.queryParam("client_id", client.clientId())
				.queryParam("redirect_uri", settings.callbackUrl(provider))
				.queryParam("response_type", "code")
				.queryParam("state", state)
				.queryParam("nonce", nonce);
		if (provider == SocialProvider.GOOGLE) {
			url.queryParam("scope", "openid email").queryParam("code_challenge", challenge)
					.queryParam("code_challenge_method", "S256");
		} else {
			url.queryParam("scope", "email").queryParam("response_mode", "form_post");
		}
		return url.build().encode().toUri();
	}

	VerifiedIdentity exchange(SocialProvider provider, String code, String verifier, String nonceDigest) {
		var client = settings.credentials(provider);
		var form = new LinkedMultiValueMap<String, String>();
		form.add("grant_type", "authorization_code");
		form.add("code", code);
		form.add("redirect_uri", settings.callbackUrl(provider).toASCIIString());
		form.add("client_id", client.clientId());
		form.add("client_secret", client.clientSecret());
		if (provider == SocialProvider.GOOGLE) form.add("code_verifier", verifier);
		TokenResponse tokens = requestTokens(provider, form);
		if (tokens == null || tokens.identityToken() == null) throw RegistrationFailure.invalidProof();
		Jwt jwt;
		try {
			jwt = decoders.get(provider).decode(tokens.identityToken());
		} catch (JwtException failure) {
			if (failure.getCause() instanceof ResourceAccessException) throw RegistrationFailure.accountAccessUnavailable();
			throw RegistrationFailure.invalidProof();
		}
		validateClaims(provider, client.clientId(), nonceDigest, jwt);
		String email = jwt.getClaimAsString("email");
		if (email != null) email = AccountSessions.normalizeEmail(email);
		if (email != null && (email.length() > 254 || !email.matches("[^@\\s]+@[^@\\s]+"))) email = null;
		boolean verified = "true".equals(jwt.getClaimAsString("email_verified"));
		String hostedDomain = jwt.getClaimAsString("hd");
		boolean authoritative = email != null && verified && (provider == SocialProvider.APPLE || email.endsWith("@gmail.com")
				|| (hostedDomain != null && !hostedDomain.isBlank()));
		return new VerifiedIdentity(provider, jwt.getSubject(), email, authoritative);
	}

	private TokenResponse requestTokens(SocialProvider provider, LinkedMultiValueMap<String, String> form) {
		try {
			return http.post().uri(endpoints.forProvider(provider).token()).contentType(MediaType.APPLICATION_FORM_URLENCODED)
					.body(form).retrieve().body(TokenResponse.class);
		} catch (RestClientResponseException failure) {
			if (failure.getStatusCode().is4xxClientError() && failure.getStatusCode().value() != 429) {
				throw RegistrationFailure.invalidProof();
			}
			throw RegistrationFailure.accountAccessUnavailable();
		} catch (RestClientException failure) {
			throw RegistrationFailure.accountAccessUnavailable();
		}
	}

	private void validateClaims(SocialProvider provider, String audience, String nonceDigest, Jwt jwt) {
		String issuer = jwt.getClaimAsString("iss");
		boolean issuerMatches = provider == SocialProvider.GOOGLE
				? "https://accounts.google.com".equals(issuer) || "accounts.google.com".equals(issuer)
				: "https://appleid.apple.com".equals(issuer);
		String nonce = jwt.getClaimAsString("nonce");
		String subject = jwt.getSubject();
		String authorizedParty = jwt.getClaimAsString("azp");
		var targets = jwt.getAudience();
		if (!issuerMatches || targets == null || !targets.contains(audience)
				|| ((targets.size() > 1 || authorizedParty != null) && !audience.equals(authorizedParty))
				|| subject == null || subject.isBlank() || subject.length() > 255
				|| nonce == null || !secrets.proofDigest(nonce).equals(nonceDigest)
				|| jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(clock.instant())
				|| jwt.getIssuedAt() == null || jwt.getIssuedAt().isAfter(clock.instant().plusSeconds(60))) {
			throw RegistrationFailure.invalidProof();
		}
	}

	private NimbusJwtDecoder decoder(String keys, RestTemplate http) {
		var decoder = NimbusJwtDecoder.withJwkSetUri(keys).restOperations(http).build();
		var timestamps = new JwtTimestampValidator(Duration.ofSeconds(60));
		timestamps.setClock(clock);
		decoder.setJwtValidator(timestamps);
		return decoder;
	}

	record VerifiedIdentity(SocialProvider provider, String subject, String email, boolean authoritative) {}
	private record TokenResponse(@JsonProperty("id_token") String identityToken) {}
}
