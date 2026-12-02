package com.buddyup.api.metrics.internal;

import java.time.LocalDate;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;
import com.buddyup.api.matchmaking.ConnectionAccepted.Area;

@RestController
class EncounterMetricsController {
	private final ActiveAccountSession accounts;
	private final EncounterMetricsService metrics;

	EncounterMetricsController(ActiveAccountSession accounts, EncounterMetricsService metrics) {
		this.accounts = accounts;
		this.metrics = metrics;
	}

	@GetMapping("/v1/admin/metrics/encounters")
	ResponseEntity<EncounterMetricTotals> getEncounterMetrics(HttpServletRequest request,
			@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate from,
			@RequestParam @DateTimeFormat(iso = ISO.DATE) LocalDate to, @RequestParam(required = false) Area area) {
		var totals = metrics.getEncounterMetrics(accounts.activeWebAccount(request, false), from, to, area);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(totals);
	}
}
