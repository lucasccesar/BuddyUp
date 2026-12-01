package com.buddyup.api.social.internal;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
class BlockController {
	private final ActiveAccountSession sessions;
	private final BlockService blocks;

	BlockController(ActiveAccountSession sessions, BlockService blocks) {
		this.sessions = sessions;
		this.blocks = blocks;
	}

	@PutMapping("/v1/blocks/{playerId}")
	ResponseEntity<Void> blockPlayer(@PathVariable UUID playerId, HttpServletRequest request) {
		blocks.blockPlayer(sessions.activeAccount(request, true), playerId);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}
}
