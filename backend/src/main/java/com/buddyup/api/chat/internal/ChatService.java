package com.buddyup.api.chat.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.chat.ChatEvidence;
import com.buddyup.api.chat.ChatModeration;
import com.buddyup.api.matchmaking.ChatInteractionLock;

@Service
class ChatService implements ChatEvidence, ChatModeration {
	private enum Mutation { WRITE_MESSAGE, MARK_READ, PRESERVE_EVIDENCE }

	private final ChatRepository chats;
	private final ActivePlayers accounts;
	private final ChatInteractionLock interactions;
	private final Clock clock;

	ChatService(ChatRepository chats, ActivePlayers accounts, ChatInteractionLock interactions, Clock clock) {
		this.chats = chats;
		this.accounts = accounts;
		this.interactions = interactions;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	ChatView view(UUID actor, UUID interaction) {
		var now = now();
		var window = visible(actor, interaction, now);
		return new ChatView(interaction, window.closesAt(), window.closesAt().plusMinutes(30), window.writableAt(now));
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	ChatMessagePage list(UUID actor, UUID interaction, long after, int limit) {
		visible(actor, interaction, now());
		if (after < 0 || limit < 1 || limit > 100) throw ChatFailure.invalid();
		var messages = chats.messages(interaction, after, limit + 1);
		if (messages.size() <= limit) return new ChatMessagePage(messages, null);
		return new ChatMessagePage(messages.subList(0, limit), messages.get(limit - 1).position());
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	ChatMessage readMessage(UUID actor, UUID interaction, UUID id) {
		visible(actor, interaction, now());
		return message(interaction, id);
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	ChatReadStatus readStatus(UUID actor, UUID interaction) {
		var window = visible(actor, interaction, now());
		var peer = actor.equals(window.firstPlayer()) ? window.secondPlayer() : window.firstPlayer();
		return new ChatReadStatus(chats.readThrough(interaction, peer));
	}

	@Transactional
	void markRead(UUID actor, UUID interaction, UUID messageId) {
		var now = prepareMutation(actor, interaction, Mutation.MARK_READ);
		long position = message(interaction, messageId).position();
		if (chats.advanceReadPosition(interaction, actor, position)) chats.recordChange(interaction, now);
	}

	@Transactional
	ChatMessage send(UUID actor, UUID interaction, SendMessage request) {
		var now = prepareMutation(actor, interaction, Mutation.WRITE_MESSAGE);
		var current = chats.message(interaction, request.id());
		if (current != null) {
			if (!actor.equals(current.authorId())) throw ChatFailure.conflict("MESSAGE_ID_CONFLICT");
			return current;
		}
		long position = chats.recordChange(interaction, now);
		return chats.insert(interaction, actor, request, position, now);
	}

	@Transactional
	ChatMessage edit(UUID actor, UUID interaction, UUID id, EditMessage request) {
		var now = prepareMutation(actor, interaction, Mutation.WRITE_MESSAGE);
		var message = ownMessage(actor, interaction, id);
		if (message.deletedAt() != null) throw ChatFailure.conflict("MESSAGE_DELETED");
		if (request.text().equals(message.text())) return message;
		chats.recordChange(interaction, now);
		return chats.edit(interaction, id, request.text(), now);
	}

	@Transactional
	void delete(UUID actor, UUID interaction, UUID id) {
		var now = prepareMutation(actor, interaction, Mutation.WRITE_MESSAGE);
		if (ownMessage(actor, interaction, id).deletedAt() != null) return;
		chats.recordChange(interaction, now);
		chats.delete(interaction, id, now);
	}

	@Override
	@Transactional
	public UUID preserve(UUID reporter, UUID interaction, UUID id, long revision) {
		OffsetDateTime now;
		ChatMessage message;
		try {
			now = prepareMutation(reporter, interaction, Mutation.PRESERVE_EVIDENCE);
			message = message(interaction, id);
		} catch (ChatFailure unavailable) {
			throw new MessageUnavailable();
		}
		if (message.deletedAt() != null) throw new MessageUnavailable();
		if (message.revision() != revision) throw new RevisionUnavailable();
		return chats.preserve(interaction, reporter, message, now);
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<MessageSnapshot> findPreserved(UUID reporter, UUID interaction, UUID message, long revision) {
		return chats.findPreserved(reporter, interaction, message, revision);
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean hideMessage(UUID interactionId, UUID messageId, OffsetDateTime now) {
		if (!chats.lockExistingConversation(interactionId) || !chats.hide(interactionId, messageId, now)) return false;
		chats.recordChange(interactionId, now);
		return true;
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	ChatEvents events(UUID actor, UUID interaction, Long after) {
		var state = view(actor, interaction);
		long latest = chats.lastChange(interaction);
		var events = after == null ? List.<Long>of() : chats.changes(interaction, after, now().minusHours(1), 32);
		return new ChatEvents(state, latest, events);
	}

	@Scheduled(initialDelayString = "${buddyup.chat.cleanup-ms:60000}",
			fixedDelayString = "${buddyup.chat.cleanup-ms:60000}")
	void purgeExpired() {
		var now = now();
		while (chats.purgeConversations(now.minusDays(7)) == 250) {
			// Each batch commits separately so message writers can make progress.
		}
		while (chats.purgeChanges(now.minusHours(1)) == 1000) {
			// Keep batches small when cleaning up after downtime.
		}
	}

	private OffsetDateTime prepareMutation(UUID actor, UUID interaction, Mutation action) {
		var reference = visible(actor, interaction, now());
		var participants = accounts.lockActivePlayers(reference.firstPlayer(), reference.secondPlayer());
		if (!participants.contains(actor)) throw new ChatFailure(HttpStatus.UNAUTHORIZED, "SESSION_REVOKED");
		interactions.lock(reference.kind(), interaction, reference.publicationId());
		chats.lockConversation(interaction);
		var now = now();
		var current = visible(actor, interaction, now);
		boolean allowed = switch (action) {
			case WRITE_MESSAGE -> current.writableAt(now) && participants.size() == 2;
			case MARK_READ -> !current.blocked() && participants.size() == 2;
			case PRESERVE_EVIDENCE -> true;
		};
		if (!allowed) throw ChatFailure.conflict("CHAT_READ_ONLY");
		return now;
	}

	private ChatWindow visible(UUID actor, UUID interaction, OffsetDateTime now) {
		var window = chats.window(actor, interaction);
		if (!window.visibleAt(now)) throw ChatFailure.notFound();
		return window;
	}

	private ChatMessage ownMessage(UUID actor, UUID interaction, UUID id) {
		var message = message(interaction, id);
		if (!actor.equals(message.authorId())) throw new ChatFailure(HttpStatus.FORBIDDEN, "ACTION_FORBIDDEN");
		return message;
	}

	private ChatMessage message(UUID interaction, UUID id) {
		var message = chats.message(interaction, id);
		if (message == null) throw new ChatFailure(HttpStatus.NOT_FOUND, "MESSAGE_NOT_FOUND");
		return message;
	}

	private OffsetDateTime now() {
		return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
	}
}

record ChatEvents(ChatView state, long latest, List<Long> changes) {
	boolean hasGapAfter(long cursor) {
		return latest > cursor && (changes.isEmpty() || changes.getFirst() != cursor + 1);
	}
}
