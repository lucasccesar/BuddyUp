package com.buddyup.api.accounts.internal;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriUtils;

import com.buddyup.api.accounts.internal.AccountSessions.Channel;
import com.buddyup.api.accounts.internal.SocialProviderClient.VerifiedIdentity;

@Service
class SocialAuthorization {
	private static final String PROOF_FORMAT = "[A-Za-z0-9_-]{43}";
	private final JdbcTemplate jdbc;
	private final RegistrationSecrets secrets;
	private final SocialLoginSettings settings;
	private final SocialProviderClient providers;
	private final Clock clock;

	SocialAuthorization(JdbcTemplate jdbc, RegistrationSecrets secrets, SocialLoginSettings settings,
			SocialProviderClient providers, Clock clock) {
		this.jdbc = jdbc;
		this.secrets = secrets;
		this.settings = settings;
		this.providers = providers;
		this.clock = clock;
	}

	@Transactional
	StartedFlow start(SocialProvider provider, Channel channel, String challenge) {
		settings.returnUrl(channel);
		var now = OffsetDateTime.now(clock);
		var id = UUID.randomUUID();
		String state = secrets.newProof();
		String nonce = secrets.newProof();
		var url = providers.authorizationUrl(provider, state, nonce, challenge);
		removeExpired(now);
		jdbc.update("""
				insert into buddyup.social_authorization_flow
				    (id, provider, channel, state_digest, nonce_digest, code_challenge, expires_at)
				values (?, ?, ?, ?, ?, ?, ?)
				""", id, provider.id(), channel.name(), secrets.proofDigest(state), secrets.proofDigest(nonce),
				challenge, now.plusMinutes(10));
		return new StartedFlow(id, url);
	}

	@Transactional
	URI callback(SocialProvider provider, String state, String code, boolean rejected) {
		if (state == null || !state.matches(PROOF_FORMAT) || (!rejected && (code == null || code.isBlank() || code.length() > 4096))) {
			throw RegistrationFailure.invalidProof();
		}
		String digest = secrets.proofDigest(state);
		var now = OffsetDateTime.now(clock);
		var rows = rejected ? jdbc.query("""
				delete from buddyup.social_authorization_flow
				where provider = ? and state_digest = ? and code_digest is null and expires_at > ? returning id, channel
				""", SocialAuthorization::destination, provider.id(), digest, now) : jdbc.query("""
				update buddyup.social_authorization_flow set code_digest = ?
				where provider = ? and state_digest = ? and code_digest is null and expires_at > ? returning id, channel
				""", SocialAuthorization::destination, secrets.proofDigest(code), provider.id(), digest, now);
		var flow = rows.stream().findFirst().orElseThrow(RegistrationFailure::invalidProof);
		String result = rejected ? "error=AUTHENTICATION_FAILED" : "exchangeCode=" + UriUtils.encode(code, StandardCharsets.UTF_8);
		return URI.create(settings.returnUrl(flow.channel()).toASCIIString() + "#flowId=" + flow.id() + "&" + result);
	}

	String exchange(SocialProvider provider, Channel channel, UUID id, String code, String verifier) {
		String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(HexFormat.of().parseHex(secrets.proofDigest(verifier)));
		var flow = jdbc.query("""
				delete from buddyup.social_authorization_flow
				where id = ? and provider = ? and channel = ? and code_digest = ? and code_challenge = ? and expires_at > ?
				returning nonce_digest, expires_at
				""", (row, index) -> new ClaimedFlow(row.getString(1), row.getObject(2, OffsetDateTime.class)), id,
				provider.id(), channel.name(), secrets.proofDigest(code), challenge, OffsetDateTime.now(clock))
				.stream().findFirst().orElseThrow(RegistrationFailure::invalidProof);
		var identity = providers.exchange(provider, code, verifier, flow.nonceDigest());
		var now = OffsetDateTime.now(clock);
		if (!flow.expiresAt().isAfter(now)) throw RegistrationFailure.invalidProof();
		String proof = secrets.newProof();
		jdbc.update("""
				insert into buddyup.social_identity_proof
				    (digest, provider, channel, subject, email, email_authoritative, expires_at)
				values (?, ?, ?, ?, ?, ?, ?)
				""", secrets.proofDigest(proof), provider.id(), channel.name(), identity.subject(), identity.email(),
				identity.authoritative(), now.plusMinutes(5));
		return proof;
	}

	VerifiedIdentity consume(String proof, SocialProvider provider, Channel channel) {
		if (proof == null || !proof.matches(PROOF_FORMAT)) throw RegistrationFailure.invalidProof();
		String providerId = provider == null ? null : provider.id();
		return jdbc.query("""
				delete from buddyup.social_identity_proof
				where digest = ? and channel = ? and provider = coalesce(?, provider) and expires_at > ?
				returning provider, subject, email, email_authoritative
				""", (row, index) -> new VerifiedIdentity(SocialProvider.fromPath(row.getString(1)), row.getString(2), row.getString(3),
						row.getBoolean(4)), secrets.proofDigest(proof), channel.name(), providerId, OffsetDateTime.now(clock))
				.stream().findFirst().orElseThrow(RegistrationFailure::invalidProof);
	}

	private void removeExpired(OffsetDateTime now) {
		jdbc.update("""
				delete from buddyup.social_authorization_flow where id in (
				    select id from buddyup.social_authorization_flow where expires_at <= ?
				    order by expires_at, id limit 32 for update skip locked)
				""", now);
		jdbc.update("""
				delete from buddyup.social_identity_proof where digest in (
				    select digest from buddyup.social_identity_proof where expires_at <= ?
				    order by expires_at, digest limit 32 for update skip locked)
				""", now);
	}

	private static FlowDestination destination(java.sql.ResultSet row, int index) throws java.sql.SQLException {
		return new FlowDestination(row.getObject(1, UUID.class), Channel.valueOf(row.getString(2)));
	}

	record StartedFlow(UUID flowId, URI authorizationUrl) {}
	private record FlowDestination(UUID id, Channel channel) {}
	private record ClaimedFlow(String nonceDigest, OffsetDateTime expiresAt) {}
}
