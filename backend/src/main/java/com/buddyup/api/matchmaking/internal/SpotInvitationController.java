package com.buddyup.api.matchmaking.internal;

import java.net.URI;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
@RequestMapping("/v1")
class SpotInvitationController {

	private final ActiveAccountSession sessions;
	private final SpotInvitationService invitations;

	SpotInvitationController(ActiveAccountSession sessions, SpotInvitationService invitations) {
		this.sessions = sessions;
		this.invitations = invitations;
	}

	@PostMapping("/invitations")
	ResponseEntity<InvitationView> createInvitation(@Valid @RequestBody CreateInvitation body, HttpServletRequest request) {
		var invitation = invitations.createInvitation(sessions.activeAccount(request, true), body);
		return ResponseEntity.created(URI.create("/v1/interactions/" + invitation.id()))
				.cacheControl(CacheControl.noStore()).body(invitation);
	}

	@GetMapping("/interactions/{interactionId}")
	ResponseEntity<InvitationView> getInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var interaction = invitations.getInteraction(sessions.activeAccount(request, false), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(interaction);
	}

	@PostMapping("/interactions/{interactionId}/accept")
	ResponseEntity<AcceptedInvitation> acceptInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var accepted = invitations.acceptInteraction(sessions.activeAccount(request, true), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(accepted);
	}

	@PostMapping("/interactions/{interactionId}/decline")
	ResponseEntity<InvitationView> declineInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var declined = invitations.declineInteraction(sessions.activeAccount(request, true), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(declined);
	}

	@PostMapping("/interactions/{interactionId}/cancel")
	ResponseEntity<InvitationView> cancelInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var cancelled = invitations.cancelInteraction(sessions.activeAccount(request, true), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cancelled);
	}
}
