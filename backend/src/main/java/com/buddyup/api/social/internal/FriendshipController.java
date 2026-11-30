package com.buddyup.api.social.internal;

import java.net.URI;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
@RequestMapping("/v1/friendships")
class FriendshipController {

	private final ActiveAccountSession sessions;
	private final FriendshipService friendships;

	FriendshipController(ActiveAccountSession sessions, FriendshipService friendships) {
		this.sessions = sessions;
		this.friendships = friendships;
	}

	@PostMapping
	ResponseEntity<Friendship> createFriendship(@Valid @RequestBody CreateFriendship body, HttpServletRequest request) {
		var friendship = friendships.createFriendship(sessions.activeAccount(request, true), body.recipientId());
		return ResponseEntity.created(URI.create("/v1/friendships/" + friendship.id()))
				.cacheControl(CacheControl.noStore()).body(friendship);
	}

	@GetMapping
	ResponseEntity<FriendshipPage> listFriendships(@RequestParam(required = false) FriendshipStatus status,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit,
			HttpServletRequest request) {
		var page = friendships.listFriendships(sessions.activeAccount(request, false), status, cursor, limit);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(page);
	}

	@GetMapping("/{friendshipId}")
	ResponseEntity<Friendship> getFriendship(@PathVariable UUID friendshipId, HttpServletRequest request) {
		var friendship = friendships.getFriendship(sessions.activeAccount(request, false), friendshipId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(friendship);
	}

	@PostMapping("/{friendshipId}/accept")
	ResponseEntity<Friendship> acceptFriendship(@PathVariable UUID friendshipId, HttpServletRequest request) {
		return transition(friendshipId, FriendshipStatus.ACCEPTED, request);
	}

	@PostMapping("/{friendshipId}/decline")
	ResponseEntity<Friendship> declineFriendship(@PathVariable UUID friendshipId, HttpServletRequest request) {
		return transition(friendshipId, FriendshipStatus.DECLINED, request);
	}

	@PostMapping("/{friendshipId}/cancel")
	ResponseEntity<Friendship> cancelFriendship(@PathVariable UUID friendshipId, HttpServletRequest request) {
		return transition(friendshipId, FriendshipStatus.CANCELLED, request);
	}

	@DeleteMapping("/{friendshipId}")
	ResponseEntity<Void> removeFriendship(@PathVariable UUID friendshipId, HttpServletRequest request) {
		friendships.transition(sessions.activeAccount(request, true), friendshipId, FriendshipStatus.REMOVED);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	private ResponseEntity<Friendship> transition(UUID id, FriendshipStatus status, HttpServletRequest request) {
		var friendship = friendships.transition(sessions.activeAccount(request, true), id, status);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(friendship);
	}
}
