package com.buddyup.api.matchmaking.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.buddyup.api.accounts.MatchmakingProfiles.GamePreferences;
import com.buddyup.api.accounts.MatchmakingProfiles.PlatformRank;
import com.buddyup.api.catalog.MatchmakingCatalog.Mode;

@Component
class PublicationRules {
	List<PositionInput> validate(PublicationKind kind, Mode mode, List<PositionInput> positions) {
		long total = 0;
		Map<UUID, Long> roleQuantities = new HashMap<>();
		for (var position : positions) {
			UUID roleId = position.roleId();
			if (mode.usesRoles() != (roleId != null)) throw PublicationFailure.invalid();
			if (roleId != null) {
				var role = mode.roles().get(roleId);
				if (role == null) throw PublicationFailure.incompatible();
				long quantity = roleQuantities.merge(roleId, position.quantity().longValue(), Long::sum);
				if (role.maxSlotsPerTeam() != null && quantity > role.maxSlotsPerTeam()) {
					throw PublicationFailure.incompatible();
				}
			}
			total += position.quantity();
			if (position.requirements() != null) {
				validateAlternatives(position.requirements().platformIds(), mode.platformIds());
				validateAlternatives(position.requirements().rankIds(), mode.rankIds());
				validateAlternatives(position.requirements().serverIds(), mode.serverIds());
			}
		}
		long requiredCapacity = total + (kind == PublicationKind.SPOT_GROUP ? 1 : 0);
		if (mode.teamSize() != null && requiredCapacity > mode.teamSize()) throw PublicationFailure.incompatible();
		return positions.stream().map(position -> position.requirements() == null
				? new PositionInput(position.roleId(), position.quantity(), new PositionRequirements(null, null, null, null))
				: position).toList();
	}

	boolean canApply(Mode mode, PublicationPositionRow position, GamePreferences profile) {
		if (position.open() == 0) return false;
		if (profile == null) return true;
		if (position.roleId() != null && !profile.roleIds().isEmpty() && !profile.roleIds().contains(position.roleId())) {
			return false;
		}
		return profile.platformIds().stream().anyMatch(platformId -> mode.platformIds().contains(platformId)
				&& permitsPlatform(position.requirements(), profile.ranks(), platformId));
	}

	List<String> warnings(Mode mode, PublicationPositionRow position, GamePreferences profile) {
		var warnings = new ArrayList<String>();
		var requirements = position.requirements();
		if (profile == null && !mode.platformIds().isEmpty()) warnings.add("PLATFORM_NOT_PROVIDED");
		if (position.roleId() != null && (profile == null || profile.roleIds().isEmpty())) warnings.add("ROLE_NOT_PROVIDED");
		if (!requirements.rankIds().isEmpty() && (profile == null || profile.ranks().stream().noneMatch(rank ->
				mode.platformIds().contains(rank.platformId())
						&& (requirements.platformIds().isEmpty() || requirements.platformIds().contains(rank.platformId()))
						&& requirements.rankIds().contains(rank.rankId())))) {
			warnings.add("RANK_NOT_PROVIDED");
		}
		if (!requirements.serverIds().isEmpty()) warnings.add("SERVER_NOT_PROVIDED");
		if (Boolean.TRUE.equals(requirements.microphoneRequired())) warnings.add("MICROPHONE_NOT_VERIFIED");
		return warnings;
	}

	private boolean permitsPlatform(PositionRequirements requirements, List<PlatformRank> ranks, UUID platformId) {
		if (!requirements.platformIds().isEmpty() && !requirements.platformIds().contains(platformId)) return false;
		if (requirements.rankIds().isEmpty()) return true;
		var platformRanks = ranks.stream().filter(rank -> rank.platformId().equals(platformId)).toList();
		return platformRanks.isEmpty()
				|| platformRanks.stream().anyMatch(rank -> requirements.rankIds().contains(rank.rankId()));
	}

	private void validateAlternatives(List<UUID> choices, Set<UUID> allowed) {
		if (new HashSet<>(choices).size() != choices.size()) throw PublicationFailure.invalid();
		if (!allowed.containsAll(choices)) throw PublicationFailure.incompatible();
	}
}
