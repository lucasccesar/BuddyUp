package com.buddyup.api.matchmaking.internal;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
@RequestMapping("/v1/matchmaking")
class MatchmakingQueryController {
	private final ActiveAccountSession sessions;
	private final MatchmakingQueryService queries;

	MatchmakingQueryController(ActiveAccountSession sessions, MatchmakingQueryService queries) {
		this.sessions = sessions;
		this.queries = queries;
	}

	@GetMapping("/home")
	ResponseEntity<HomeSummary> getHomeSummary(HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(queries.getHomeSummary(sessions.activeAccount(request, false)));
	}

	@GetMapping("/discovery")
	ResponseEntity<MatchmakingPage<DiscoveryItem>> searchDiscovery(@RequestParam DiscoveryKind kind,
			@RequestParam(required = false) UUID gameId, @RequestParam(required = false) String languages,
			@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit,
			HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(queries.searchDiscovery(sessions.activeAccount(request, false), kind, gameId, languages, cursor, limit));
	}

	@GetMapping("/activities")
	ResponseEntity<MatchmakingPage<MatchmakingActivity>> listOwnActivities(@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "20") int limit, HttpServletRequest request) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(queries.listOwnActivities(sessions.activeAccount(request, false), cursor, limit));
	}
}
