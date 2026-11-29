package com.buddyup.api.accounts.internal;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

record PlayerProfileUpdate(
		@NotBlank @Size(max = 100) String name,
		@NotBlank @Size(max = 40) String nickname,
		@NotBlank @Size(max = 64) String region,
		@NotNull @Size(min = 1, max = 20) List<@NotNull @Pattern(regexp = "[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")
				@Size(max = 35) String> languages,
		@Size(max = 500) String bio,
		@Size(max = 2048) String avatarUrl) {}

record PlayerProfileView(UUID playerId, String name, String nickname, String region,
		List<String> languages, String bio, String avatarUrl, List<PlayerGameProfileView> games) {}

record PlayerGameProfileUpdate(
		@NotNull @Size(min = 1, max = 20) List<@Valid @NotNull PlayerPlatformInput> platforms,
		@NotNull @Size(max = 50) List<@NotNull UUID> roleIds,
		@NotNull @Size(max = 100) List<@Valid @NotNull PlayerMetricInput> metrics) {}

record PlayerPlatformInput(@NotNull UUID platformId, @NotBlank @Size(max = 100) String gameIdentifier,
		@Size(max = 2048) String statsUrl, boolean primary) {}

record PlayerMetricInput(@NotNull UUID modeId, @NotNull UUID platformId,
		@NotBlank @Size(max = 40) String contextCode,
		@NotBlank @Size(max = 40) String metricType,
		UUID rankId, @Digits(integer = 12, fraction = 4) BigDecimal numericValue, UUID mapId) {}

record PlayerGameProfileView(UUID gameId, List<PlayerPlatformView> platforms, List<UUID> roleIds,
		List<PlayerMetricView> metrics, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

record PlayerPlatformView(UUID platformId, String gameIdentifier, String statsUrl, boolean primary) {}

record PlayerMetricView(UUID modeId, UUID platformId, String contextCode, String metricType,
		UUID rankId, BigDecimal numericValue, UUID mapId, OffsetDateTime updatedAt) {}
