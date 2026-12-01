package com.buddyup.api.recognition.internal;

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
class ComplimentController {
	private final ActiveAccountSession sessions;
	private final ComplimentService compliments;

	ComplimentController(ActiveAccountSession sessions, ComplimentService compliments) {
		this.sessions = sessions;
		this.compliments = compliments;
	}

	@GetMapping("/interactions/{interactionId}/compliments")
	ResponseEntity<ComplimentOptions> getComplimentOptions(@PathVariable UUID interactionId, HttpServletRequest request) {
		var options = compliments.getComplimentOptions(sessions.activeAccount(request, false), interactionId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(options);
	}

	@PostMapping("/interactions/{interactionId}/compliments")
	ResponseEntity<Void> sendCompliment(@PathVariable UUID interactionId, @Valid @RequestBody CreateCompliment input,
			HttpServletRequest request) {
		compliments.sendCompliment(sessions.activeAccount(request, true), interactionId, input);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@GetMapping("/profiles/{playerId}/compliments")
	ResponseEntity<ComplimentTotals> getProfileCompliments(@PathVariable UUID playerId, HttpServletRequest request) {
		var viewer = sessions.activeAccount(request, false);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(compliments.getProfileCompliments(viewer, playerId));
	}
}
