package com.buddyup.api.matchmaking.internal;

import java.net.URI;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
@RequestMapping("/v1/publications")
class PublicationController {
	private final ActiveAccountSession sessions;
	private final PublicationService publications;
	private final ApplicationService applications;

	PublicationController(ActiveAccountSession sessions, PublicationService publications,
			ApplicationService applications) {
		this.sessions = sessions;
		this.publications = publications;
		this.applications = applications;
	}

	@PostMapping
	ResponseEntity<PublicationView> createPublication(@Valid @RequestBody CreatePublication body,
			HttpServletRequest request) {
		var publication = publications.createPublication(sessions.activeAccount(request, true), body);
		return ResponseEntity.created(URI.create("/v1/publications/" + publication.id()))
				.cacheControl(CacheControl.noStore()).body(publication);
	}

	@GetMapping("/{publicationId}")
	ResponseEntity<PublicationView> getPublication(@PathVariable UUID publicationId, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(publications.getPublication(sessions.activeAccount(request, false), publicationId));
	}

	@PatchMapping("/{publicationId}")
	ResponseEntity<PublicationView> updatePublication(@PathVariable UUID publicationId,
			@Valid @RequestBody UpdatePublication body, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(publications.updatePublication(publicationId, sessions.activeAccount(request, true), body));
	}

	@PostMapping("/{publicationId}/close")
	ResponseEntity<PublicationView> closePublication(@PathVariable UUID publicationId, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(publications.closePublication(publicationId, sessions.activeAccount(request, true)));
	}

	@PostMapping("/{publicationId}/reopen")
	ResponseEntity<PublicationView> reopenRecruitmentPublication(@PathVariable UUID publicationId, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(publications.reopenRecruitmentPublication(publicationId, sessions.activeAccount(request, true)));
	}

	@PostMapping("/{publicationId}/renew")
	ResponseEntity<PublicationView> renewPublication(@PathVariable UUID publicationId, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(publications.renewPublication(publicationId, sessions.activeAccount(request, true)));
	}

	@PostMapping("/{publicationId}/applications")
	ResponseEntity<InteractionView> applyToPublication(@PathVariable UUID publicationId,
			@Valid @RequestBody ApplicationRequest body, HttpServletRequest request) {
		var application = applications.applyToPublication(sessions.activeAccount(request, true), publicationId, body);
		return ResponseEntity.created(URI.create("/v1/interactions/" + application.id()))
				.cacheControl(CacheControl.noStore()).body(application);
	}
}
