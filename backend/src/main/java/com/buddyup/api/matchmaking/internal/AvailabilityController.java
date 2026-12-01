package com.buddyup.api.matchmaking.internal;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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
@RequestMapping("/v1/availabilities")
class AvailabilityController {

	private final ActiveAccountSession sessions;
	private final AvailabilityService availabilities;

	AvailabilityController(ActiveAccountSession sessions, AvailabilityService availabilities) {
		this.sessions = sessions;
		this.availabilities = availabilities;
	}

	@PostMapping
	ResponseEntity<AvailabilityBatch> createAvailabilities(@Valid @RequestBody CreateAvailability body,
			HttpServletRequest request) {
		var created = availabilities.createAvailabilities(sessions.activeAccount(request, true), body);
		return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(created);
	}

	@GetMapping
	ResponseEntity<AvailabilityBatch> listOwnAvailabilities(@RequestParam(required = false) AvailabilityKind kind,
			HttpServletRequest request) {
		var items = availabilities.listOwnAvailabilities(sessions.activeAccount(request, false), kind);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(items);
	}

	@GetMapping("/{availabilityId}")
	ResponseEntity<Availability> getAvailability(@PathVariable UUID availabilityId, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(availabilities.getAvailability(sessions.activeAccount(request, false), availabilityId));
	}

	@DeleteMapping("/{availabilityId}")
	ResponseEntity<Availability> cancelAvailability(@PathVariable UUID availabilityId, HttpServletRequest request) {
		var item = availabilities.cancelAvailability(sessions.activeAccount(request, true), availabilityId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(item);
	}

	@PostMapping("/{availabilityId}/renew")
	ResponseEntity<Availability> renewAvailability(@PathVariable UUID availabilityId, HttpServletRequest request) {
		var item = availabilities.renewAvailability(sessions.activeAccount(request, true), availabilityId);
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(item);
	}
}
