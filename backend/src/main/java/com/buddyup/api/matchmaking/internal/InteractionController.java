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
class InteractionController {

	private final ActiveAccountSession sessions;
	private final InvitationService invitations;
	private final ApplicationService applications;
	private final SpotDepartureService departures;

	InteractionController(ActiveAccountSession sessions, InvitationService invitations,
			ApplicationService applications, SpotDepartureService departures) {
		this.sessions = sessions;
		this.invitations = invitations;
		this.applications = applications;
		this.departures = departures;
	}

	@PostMapping("/invitations")
	ResponseEntity<InteractionView> createInvitation(@Valid @RequestBody CreateInvitation body, HttpServletRequest request) {
		var invitation = invitations.createInvitation(sessions.activeAccount(request, true), body);
		return ResponseEntity.created(URI.create("/v1/interactions/" + invitation.id()))
				.cacheControl(CacheControl.noStore()).body(invitation);
	}

	@GetMapping("/interactions/{interactionId}")
	ResponseEntity<InteractionView> getInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var actor = sessions.activeAccount(request, false);
		var interaction = applications.hasApplication(interactionId) ? applications.getInteraction(actor, interactionId)
				: invitations.getInteraction(actor, interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(interaction);
	}

	@PostMapping("/interactions/{interactionId}/accept")
	ResponseEntity<AcceptedInteraction> acceptInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var actor = sessions.activeAccount(request, true);
		var accepted = applications.hasApplication(interactionId) ? applications.acceptInteraction(actor, interactionId)
				: invitations.acceptInteraction(actor, interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(accepted);
	}

	@PostMapping("/interactions/{interactionId}/decline")
	ResponseEntity<InteractionView> declineInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var actor = sessions.activeAccount(request, true);
		var declined = applications.hasApplication(interactionId) ? applications.declineInteraction(actor, interactionId)
				: invitations.declineInteraction(actor, interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(declined);
	}

	@PostMapping("/interactions/{interactionId}/cancel")
	ResponseEntity<InteractionView> cancelInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var actor = sessions.activeAccount(request, true);
		var cancelled = applications.hasApplication(interactionId) ? applications.cancelInteraction(actor, interactionId)
				: invitations.cancelInteraction(actor, interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(cancelled);
	}

	@PostMapping("/interactions/{interactionId}/reconfirm")
	ResponseEntity<InteractionView> reconfirmApplication(@PathVariable UUID interactionId, HttpServletRequest request) {
		var interaction = applications.reconfirmApplication(sessions.activeAccount(request, true), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(interaction);
	}

	@PostMapping("/interactions/{interactionId}/leave")
	ResponseEntity<DepartureOutcome> leaveAcceptedInteraction(@PathVariable UUID interactionId, HttpServletRequest request) {
		var outcome = departures.leaveAcceptedInteraction(sessions.activeAccount(request, true), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(outcome);
	}

	@PostMapping("/interactions/{interactionId}/remove")
	ResponseEntity<DepartureOutcome> removeAcceptedParticipant(@PathVariable UUID interactionId, HttpServletRequest request) {
		var outcome = departures.removeAcceptedParticipant(sessions.activeAccount(request, true), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(outcome);
	}
}
