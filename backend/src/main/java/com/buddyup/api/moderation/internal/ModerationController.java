package com.buddyup.api.moderation.internal;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
class ModerationController {
	private final ActiveAccountSession accounts;
	private final ModerationService service;
	private final ModerationActions actions;

	ModerationController(ActiveAccountSession accounts, ModerationService service, ModerationActions actions) {
		this.accounts = accounts;
		this.service = service;
		this.actions = actions;
	}

	@PostMapping("/v1/reports")
	ResponseEntity<ReportReceipt> report(@Valid @RequestBody ReportRequest body, HttpServletRequest request) {
		var result = service.report(accounts.activeAccount(request, true), body);
		return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
	}

	@GetMapping("/v1/admin/moderation/reports")
	ResponseEntity<ReportPage> list(@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit, HttpServletRequest request) {
		var result = service.list(accounts.activeWebAccount(request, false), cursor, limit);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
	}

	@PostMapping("/v1/admin/moderation/reports/{reportId}/evidence-accesses")
	ResponseEntity<ReportEvidence> accessEvidence(@PathVariable UUID reportId,
			@Valid @RequestBody EvidenceAccessRequest body, HttpServletRequest request) {
		var result = service.accessEvidence(accounts.activeWebAccount(request, true), reportId, body.reason());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
	}

	@PostMapping("/v1/admin/moderation/reports/{reportId}/actions")
	ResponseEntity<ModerationAction> applyAction(@PathVariable UUID reportId,
			@Valid @RequestBody ModerationActionRequest body, HttpServletRequest request) {
		var result = actions.apply(accounts.activeWebAccount(request, true), reportId, body);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
	}
}
