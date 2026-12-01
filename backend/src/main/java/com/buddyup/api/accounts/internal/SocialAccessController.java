package com.buddyup.api.accounts.internal;

import java.net.URI;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.internal.AccountAccessController.LoginResponse;
import com.buddyup.api.accounts.internal.AccountSessions.Channel;
import com.buddyup.api.accounts.internal.SocialAuthorization.StartedFlow;

@RestController
class SocialAccessController {
	private static final String PROVIDER = "/v1/auth/social/{provider}";
	private static final String IDENTITY = "/v1/accounts/me/login-identities/{provider}";
	private final SocialAuthorization authorization;
	private final SocialAccounts accounts;
	private final AccountCredentials credentials;
	private final AccountAttemptLimits limits;

	SocialAccessController(SocialAuthorization authorization, SocialAccounts accounts, AccountCredentials credentials,
			AccountAttemptLimits limits) {
		this.authorization = authorization;
		this.accounts = accounts;
		this.credentials = credentials;
		this.limits = limits;
	}

	@PostMapping(PROVIDER + "/flows")
	ResponseEntity<StartedFlow> startSocialAuthorization(@PathVariable String provider, @Valid @RequestBody FlowRequest body,
			HttpServletRequest request) {
		var issuer = SocialProvider.fromPath(provider);
		credentials.requireLoginChannel(request, body.client());
		limits.check("social-flow", request.getRemoteAddr(), body.codeChallenge(), 120, 20);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(authorization.start(issuer, body.client(), body.codeChallenge()));
	}

	@GetMapping("/v1/auth/social/google/callback")
	ResponseEntity<Void> googleCallback(@RequestParam(required = false) String state, @RequestParam(required = false) String code,
			@RequestParam(required = false) String error) {
		return redirect(authorization.callback(SocialProvider.GOOGLE, state, code, error != null));
	}

	@PostMapping(value = "/v1/auth/social/apple/callback", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
	ResponseEntity<Void> appleCallback(@RequestParam(required = false) String state, @RequestParam(required = false) String code,
			@RequestParam(required = false) String error) {
		return redirect(authorization.callback(SocialProvider.APPLE, state, code, error != null));
	}

	@PostMapping(PROVIDER + "/proofs")
	ResponseEntity<ProviderProof> exchangeSocialAuthorization(@PathVariable String provider, @Valid @RequestBody ProofRequest body,
			HttpServletRequest request) {
		var issuer = SocialProvider.fromPath(provider);
		var channel = credentials.loginChannel(request);
		limits.check("social-exchange", request.getRemoteAddr(), body.flowId().toString(), 120, 20);
		String proof = authorization.exchange(issuer, channel, body.flowId(), body.exchangeCode(), body.codeVerifier());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ProviderProof(proof));
	}

	@PostMapping(PROVIDER + "/login")
	ResponseEntity<LoginResponse> loginWithProvider(@PathVariable String provider, @Valid @RequestBody LoginRequest body,
			HttpServletRequest request) {
		var issuer = SocialProvider.fromPath(provider);
		credentials.requireLoginChannel(request, body.client());
		limits.check("social-login", request.getRemoteAddr(), body.providerProof(), 120, 20);
		var identity = authorization.consume(body.providerProof(), issuer, body.client());
		return AccountAccessController.loginResponse(body.client(), accounts.login(identity, body.client(), Boolean.TRUE.equals(body.rememberMe())));
	}

	@PostMapping("/v1/accounts/me/profile-completion")
	ResponseEntity<Void> completeSocialProfile(@Valid @RequestBody RegistrationProfile body, HttpServletRequest request) {
		accounts.completeProfile(credentials.credential(request, true), body);
		return noContent();
	}

	@PutMapping(IDENTITY)
	ResponseEntity<Void> linkLoginIdentity(@PathVariable String provider, @Valid @RequestBody LinkRequest body,
			HttpServletRequest request) {
		accounts.link(credentials.credential(request, true), SocialProvider.fromPath(provider), body.providerProof(), body.reauthenticationToken());
		return noContent();
	}

	@DeleteMapping(IDENTITY)
	ResponseEntity<Void> unlinkLoginIdentity(@PathVariable String provider,
			@RequestHeader(value = "X-Reauthentication-Token", required = false) String reauthentication, HttpServletRequest request) {
		accounts.unlink(credentials.credential(request, true), SocialProvider.fromPath(provider), reauthentication);
		return noContent();
	}

	@PutMapping("/v1/accounts/me/password")
	ResponseEntity<Void> setFirstPassword(@Valid @RequestBody FirstPassword body,
			@RequestHeader(value = "X-Reauthentication-Token", required = false) String reauthentication, HttpServletRequest request) {
		accounts.setFirstPassword(credentials.credential(request, true), reauthentication, body.password());
		return noContent();
	}

	private ResponseEntity<Void> noContent() {
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	private ResponseEntity<Void> redirect(URI destination) {
		return ResponseEntity.status(HttpStatus.SEE_OTHER).location(destination).cacheControl(CacheControl.noStore())
				.header("Referrer-Policy", "no-referrer").build();
	}

	record FlowRequest(@NotNull Channel client, @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{43}") String codeChallenge) {}

	record ProofRequest(@NotNull UUID flowId, @NotBlank @Size(max = 4096) String exchangeCode,
			@NotNull @Pattern(regexp = "[A-Za-z0-9._~-]{43,128}") String codeVerifier) {}

	record ProviderProof(String providerProof) {}

	record LoginRequest(@NotNull Channel client, Boolean rememberMe, @NotBlank @Size(max = 4096) String providerProof) {}

	record LinkRequest(@NotBlank @Size(max = 4096) String providerProof, @NotBlank @Size(max = 4096) String reauthenticationToken) {}

	record FirstPassword(@NotBlank @Size(min = 12, max = 128) String password) {}
}
