package com.buddyup.api.moderation.internal;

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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
class NoShowController {
	private static final String CASES = "/v1/no-show-cases";
	private static final String QUEUE = "/v1/admin/moderation/no-show-cases";
	private final ActiveAccountSession accounts;
	private final NoShowCaseService cases;

	NoShowController(ActiveAccountSession accounts, NoShowCaseService cases) {
		this.accounts = accounts;
		this.cases = cases;
	}

	@PostMapping(CASES)
	ResponseEntity<NoShowCaseView> createNoShowCase(HttpServletRequest request, @Valid @RequestBody CreateNoShowCase body) {
		var result = cases.createNoShowCase(accounts.activeAccount(request, true), body);
		return ResponseEntity.created(URI.create(CASES + "/" + result.id())).cacheControl(CacheControl.noStore()).body(result);
	}

	@GetMapping(CASES)
	ResponseEntity<NoShowPage> listNoShowCases(HttpServletRequest request, @RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit) {
		return ok(cases.listNoShowCases(accounts.activeAccount(request, false), cursor, limit));
	}

	@GetMapping(CASES + "/{caseId}")
	ResponseEntity<NoShowCaseDetail> getNoShowCase(HttpServletRequest request, @PathVariable UUID caseId) {
		return ok(cases.getNoShowCase(accounts.activeAccount(request, false), caseId));
	}

	@PostMapping(CASES + "/{caseId}/contest")
	ResponseEntity<NoShowCaseView> contestNoShowCase(HttpServletRequest request, @PathVariable UUID caseId,
			@Valid @RequestBody ContestNoShowCase body) {
		return ok(cases.contestNoShowCase(accounts.activeAccount(request, true), caseId, body));
	}

	@GetMapping(QUEUE)
	ResponseEntity<NoShowPage> listModerationQueue(HttpServletRequest request, @RequestParam(defaultValue = "OPEN") NoShowStatus status,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
		return ok(cases.listModerationQueue(accounts.activeWebAccount(request, false), status, cursor, limit));
	}

	@PostMapping(QUEUE + "/{caseId}/evidence-accesses")
	ResponseEntity<NoShowEvidence> accessNoShowEvidence(HttpServletRequest request, @PathVariable UUID caseId,
			@Valid @RequestBody EvidenceAccessRequest body) {
		return ok(cases.accessNoShowEvidence(accounts.activeWebAccount(request, true), caseId, body.reason()));
	}

	@PostMapping(QUEUE + "/{caseId}/triage")
	ResponseEntity<NoShowCaseView> triageNoShowCase(HttpServletRequest request, @PathVariable UUID caseId,
			@Valid @RequestBody EvidenceAccessRequest body) {
		return ok(cases.triageNoShowCase(accounts.activeWebAccount(request, true), caseId, body.reason()));
	}

	@PostMapping(QUEUE + "/{caseId}/decisions")
	ResponseEntity<NoShowCaseView> decideNoShowCase(HttpServletRequest request, @PathVariable UUID caseId,
			@Valid @RequestBody DecideNoShowCase body) {
		return ok(cases.decideNoShowCase(accounts.activeWebAccount(request, true), caseId, body));
	}

	@GetMapping("/v1/admin/moderation/no-show-counts/{playerId}")
	ResponseEntity<ConfirmedNoShowCount> getConfirmedNoShows(HttpServletRequest request, @PathVariable UUID playerId) {
		return ok(cases.getConfirmedNoShows(accounts.activeWebAccount(request, false), playerId));
	}

	private <T> ResponseEntity<T> ok(T body) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
	}
}
