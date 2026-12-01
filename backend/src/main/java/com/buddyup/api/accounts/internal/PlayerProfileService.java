package com.buddyup.api.accounts.internal;

import java.net.URI;
import java.text.Normalizer;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.MatchmakingProfiles;
import com.buddyup.api.accounts.PlayerGameRemoved;
import com.buddyup.api.catalog.CatalogProfileReferences;
import com.buddyup.api.catalog.CatalogProfileReferences.Game;
import com.buddyup.api.catalog.MatchmakingCatalog;

@Service
class PlayerProfileService implements MatchmakingProfiles {
	private final PlayerProfileRepository profiles;
	private final CatalogProfileReferences catalog;
	private final MatchmakingCatalog matchmakingCatalog;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	PlayerProfileService(PlayerProfileRepository profiles, CatalogProfileReferences catalog, MatchmakingCatalog matchmakingCatalog,
			ApplicationEventPublisher events, Clock clock) {
		this.profiles = profiles;
		this.catalog = catalog;
		this.matchmakingCatalog = matchmakingCatalog;
		this.events = events;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	PlayerProfileView profile(UUID playerId) {
		return requireProfile(profiles.profile(playerId));
	}

	@Transactional(readOnly = true)
	PlayerProfileView publicProfile(UUID viewer, UUID playerId) {
		return requireProfile(profiles.profile(playerId, true, viewer));
	}

	private PlayerProfileView requireProfile(PlayerProfileView profile) {
		if (profile == null) throw PlayerProfileFailure.notFound("PROFILE_NOT_FOUND");
		return profile;
	}

	@Transactional
	PlayerProfileView update(UUID playerId, PlayerProfileUpdate request) {
		lockActiveAccount(playerId);
		String nickname = Normalizer.normalize(request.nickname().strip(), Normalizer.Form.NFC);
		String key = nickname.toLowerCase(Locale.ROOT);
		List<String> languages = request.languages().stream()
				.map(language -> Locale.forLanguageTag(language).toLanguageTag()).distinct().toList();
		try {
			profiles.updateProfile(playerId, request.name().strip(), nickname, key, request.region().strip(),
					request.bio() == null || request.bio().isBlank() ? null : request.bio().strip(),
					validatedUrl(request.avatarUrl()), languages);
		} catch (DuplicateKeyException failure) {
			throw PlayerProfileFailure.conflict("NICKNAME_UNAVAILABLE");
		}
		return profile(playerId);
	}

	@Transactional(readOnly = true)
	PlayerGameProfileView game(UUID playerId, UUID gameId) {
		PlayerGameProfileView game = profiles.game(playerId, gameId);
		if (game == null) throw PlayerProfileFailure.notFound("GAME_PROFILE_NOT_FOUND");
		return game;
	}

	@Override
	public GamePreferences gamePreferences(UUID playerId, UUID gameId, UUID modeId) {
		var profile = profiles.game(playerId, gameId);
		if (profile == null) return null;
		var platforms = profile.platforms().stream().map(PlayerPlatformView::platformId).collect(Collectors.toSet());
		var ranks = profile.metrics().stream()
				.filter(metric -> metric.modeId().equals(modeId) && metric.rankId() != null)
				.map(metric -> new PlatformRank(metric.platformId(), metric.rankId())).distinct().toList();
		return new GamePreferences(platforms, Set.copyOf(profile.roleIds()), ranks);
	}

	@Override
	public Map<UUID, GamePreferences> gamePreferences(Set<UUID> playerIds, UUID gameId, UUID modeId) {
		return profiles.gamePreferences(playerIds, gameId, modeId);
	}

	@Transactional
	PlayerGameProfileView saveGame(UUID playerId, UUID publicGameId, PlayerGameProfileUpdate request) {
		lockActiveAccount(playerId);
		Game game = catalog.game(publicGameId)
				.orElseThrow(() -> PlayerProfileFailure.notFound("GAME_NOT_FOUND"));
		List<ResolvedPlatform> platforms = resolvePlatforms(game, request.platforms());
		List<UUID> roles = resolveRoles(game, request.roleIds());
		List<ResolvedMetric> metrics = resolveMetrics(game, platforms, request.metrics());
		OffsetDateTime now = OffsetDateTime.now(clock);
		UUID profileId = profiles.existingGame(playerId, game);
		if (profileId == null) {
			profileId = UUID.randomUUID();
			profiles.createGame(profileId, playerId, game, now);
		} else {
			profiles.clearGame(profileId);
			profiles.touchGame(profileId, now);
		}
		for (ResolvedPlatform platform : platforms) {
			profiles.addPlatform(profileId, game, platform.rawId(), platform.identifier(),
					platform.statsUrl(), platform.primary());
		}
		for (UUID role : roles) profiles.addRole(profileId, game, role);
		for (ResolvedMetric metric : metrics) {
			profiles.addMetric(profileId, game, metric.modeId(), metric.platformId(), metric.contextCode(),
					metric.metricType(), metric.rankId(), metric.numericValue(), metric.mapId(), now);
		}
		return game(playerId, publicGameId);
	}

	@Transactional
	void removeGame(UUID playerId, UUID publicGameId) {
		matchmakingCatalog.lockForPublication();
		lockActiveAccount(playerId);
		var game = profiles.deleteGame(playerId, publicGameId);
		if (game == null) throw PlayerProfileFailure.notFound("GAME_PROFILE_NOT_FOUND");
		events.publishEvent(new PlayerGameRemoved(playerId, game.sourceCatalog(), game.rawId(), OffsetDateTime.now(clock)));
	}

	private void lockActiveAccount(UUID playerId) {
		if (!profiles.lockActiveAccount(playerId)) throw RegistrationFailure.sessionRevoked();
	}

	private List<ResolvedPlatform> resolvePlatforms(Game game, List<PlayerPlatformInput> input) {
		if (input.stream().filter(PlayerPlatformInput::primary).count() != 1) throw PlayerProfileFailure.invalid();
		Set<UUID> ids = new HashSet<>();
		List<ResolvedPlatform> result = new ArrayList<>();
		for (PlayerPlatformInput platform : input) {
			if (!ids.add(platform.platformId())) throw PlayerProfileFailure.invalid();
			UUID rawId = catalog.platform(game, platform.platformId())
					.orElseThrow(PlayerProfileFailure::invalid);
			String statsUrl = validatedUrl(platform.statsUrl());
			result.add(new ResolvedPlatform(platform.platformId(), rawId,
					platform.gameIdentifier().strip(), statsUrl, platform.primary()));
		}
		return result;
	}

	private List<UUID> resolveRoles(Game game, List<UUID> input) {
		if (new HashSet<>(input).size() != input.size()) throw PlayerProfileFailure.invalid();
		List<UUID> result = new ArrayList<>();
		for (UUID role : input) result.add(catalog.role(game, role).orElseThrow(PlayerProfileFailure::invalid));
		return result;
	}

	private List<ResolvedMetric> resolveMetrics(Game game, List<ResolvedPlatform> platforms,
			List<PlayerMetricInput> input) {
		Set<MetricKey> keys = new HashSet<>();
		List<ResolvedMetric> result = new ArrayList<>();
		for (PlayerMetricInput metric : input) {
			if (metric.rankId() == null && metric.numericValue() == null) throw PlayerProfileFailure.invalid();
			var platform = platforms.stream().filter(item -> item.publicId().equals(metric.platformId()))
					.findFirst().orElseThrow(PlayerProfileFailure::invalid);
			var mode = catalog.mode(game, metric.modeId()).orElseThrow(PlayerProfileFailure::invalid);
			UUID rankId = metric.rankId() == null ? null
					: catalog.rank(mode, metric.rankId()).orElseThrow(PlayerProfileFailure::invalid);
			UUID mapId = metric.mapId() == null ? null
					: catalog.map(mode, metric.mapId()).orElseThrow(PlayerProfileFailure::invalid);
			String context = metric.contextCode().strip();
			String type = metric.metricType().strip();
			if (!keys.add(new MetricKey(mode.rawId(), platform.rawId(), context, type, mapId))) {
				throw PlayerProfileFailure.invalid();
			}
			result.add(new ResolvedMetric(mode.rawId(), platform.rawId(), context, type, rankId,
					metric.numericValue(), mapId));
		}
		return result;
	}

	private String validatedUrl(String value) {
		if (value == null || value.isBlank()) return null;
		try {
			URI url = URI.create(value.strip());
			if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null
					|| url.getUserInfo() != null || url.getFragment() != null) {
				throw PlayerProfileFailure.invalid();
			}
			return url.toString();
		} catch (IllegalArgumentException failure) {
			throw PlayerProfileFailure.invalid();
		}
	}

	private record ResolvedPlatform(UUID publicId, UUID rawId, String identifier,
			String statsUrl, boolean primary) {}
	private record MetricKey(UUID modeId, UUID platformId, String contextCode, String metricType, UUID mapId) {}
	private record ResolvedMetric(UUID modeId, UUID platformId, String contextCode, String metricType,
			UUID rankId, java.math.BigDecimal numericValue, UUID mapId) {}
}
