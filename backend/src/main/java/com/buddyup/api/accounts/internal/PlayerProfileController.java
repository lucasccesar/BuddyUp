package com.buddyup.api.accounts.internal;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/profiles")
class PlayerProfileController {
	private final AccountCredentials credentials;
	private final PlayerProfileService profiles;

	PlayerProfileController(AccountCredentials credentials, PlayerProfileService profiles) {
		this.credentials = credentials;
		this.profiles = profiles;
	}

	@GetMapping("/me")
	ResponseEntity<PlayerProfileView> ownProfile(HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(profiles.profile(credentials.activeAccount(request, false)));
	}

	@GetMapping("/{playerId}")
	ResponseEntity<PlayerProfileView> playerProfile(@PathVariable UUID playerId, HttpServletRequest request) {
		var viewer = credentials.activeAccount(request, false);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profiles.publicProfile(viewer, playerId));
	}

	@PutMapping("/me")
	ResponseEntity<PlayerProfileView> updateProfile(@Valid @RequestBody PlayerProfileUpdate body,
			HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(profiles.update(credentials.activeAccount(request, true), body));
	}

	@GetMapping("/me/games/{gameId}")
	ResponseEntity<PlayerGameProfileView> ownGame(@PathVariable UUID gameId, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(profiles.game(credentials.activeAccount(request, false), gameId));
	}

	@PutMapping("/me/games/{gameId}")
	ResponseEntity<PlayerGameProfileView> saveGame(@PathVariable UUID gameId,
			@Valid @RequestBody PlayerGameProfileUpdate body, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(profiles.saveGame(credentials.activeAccount(request, true), gameId, body));
	}

	@DeleteMapping("/me/games/{gameId}")
	ResponseEntity<Void> removeGame(@PathVariable UUID gameId, HttpServletRequest request) {
		profiles.removeGame(credentials.activeAccount(request, true), gameId);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}
}
