package com.buddyup.api.chat.internal;

import java.net.URI;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.buddyup.api.accounts.ActiveAccountSession;

@RestController
@RequestMapping("/v1/chats/{interactionId}")
class ChatController {
	private final ActiveAccountSession accounts;
	private final ChatService chats;
	private final ChatStream stream;

	ChatController(ActiveAccountSession accounts, ChatService chats, ChatStream stream) {
		this.accounts = accounts;
		this.chats = chats;
		this.stream = stream;
	}

	@GetMapping
	ResponseEntity<ChatView> chat(HttpServletRequest request, @PathVariable UUID interactionId) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(chats.view(accounts.activeAccount(request, false), interactionId));
	}

	@GetMapping("/read-status")
	ResponseEntity<ChatReadStatus> readStatus(HttpServletRequest request, @PathVariable UUID interactionId) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(chats.readStatus(accounts.activeAccount(request, false), interactionId));
	}

	@PutMapping("/read-status")
	ResponseEntity<Void> markRead(HttpServletRequest request, @PathVariable UUID interactionId,
			@Valid @RequestBody MarkChatRead body) {
		chats.markRead(accounts.activeAccount(request, true), interactionId, body.messageId());
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@GetMapping("/messages")
	ResponseEntity<ChatMessagePage> list(HttpServletRequest request, @PathVariable UUID interactionId,
			@RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "50") int limit) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(chats.list(accounts.activeAccount(request, false), interactionId, after, limit));
	}

	@PostMapping("/messages")
	ResponseEntity<ChatMessage> send(HttpServletRequest request, @PathVariable UUID interactionId,
			@Valid @RequestBody SendMessage body) {
		var message = chats.send(accounts.activeAccount(request, true), interactionId, body);
		return ResponseEntity.created(URI.create("/v1/chats/" + interactionId + "/messages/" + message.id()))
				.cacheControl(CacheControl.noStore()).body(message);
	}

	@GetMapping("/messages/{messageId}")
	ResponseEntity<ChatMessage> message(HttpServletRequest request, @PathVariable UUID interactionId,
			@PathVariable UUID messageId) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(chats.readMessage(accounts.activeAccount(request, false), interactionId, messageId));
	}

	@PatchMapping("/messages/{messageId}")
	ResponseEntity<ChatMessage> edit(HttpServletRequest request, @PathVariable UUID interactionId,
			@PathVariable UUID messageId, @Valid @RequestBody EditMessage body) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(chats.edit(accounts.activeAccount(request, true), interactionId, messageId, body));
	}

	@DeleteMapping("/messages/{messageId}")
	ResponseEntity<Void> delete(HttpServletRequest request, @PathVariable UUID interactionId,
			@PathVariable UUID messageId) {
		chats.delete(accounts.activeAccount(request, true), interactionId, messageId);
		return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
	}

	@GetMapping(path = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	ResponseEntity<SseEmitter> events(HttpServletRequest request, @PathVariable UUID interactionId,
			@RequestHeader(name = "Last-Event-ID", required = false) String lastEventId) {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(stream.open(accounts.subscriptionAccount(request), interactionId, lastEventId));
	}
}
