package com.buddyup.api.recognition.internal;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.ActivePlayers;
import com.buddyup.api.catalog.CatalogProfileReferences;
import com.buddyup.api.matchmaking.ConnectionAccepted;
import com.buddyup.api.matchmaking.MatchmakingConnections;
import com.buddyup.api.notifications.ActivityNotices;
import com.buddyup.api.notifications.ActivityNotices.Notice;
import com.buddyup.api.social.PlayerBlocks;
import com.buddyup.api.tasks.TaskHandler;
import com.buddyup.api.tasks.TaskOrigin;
import com.buddyup.api.tasks.TaskQueue;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class ComplimentReminder implements TaskHandler {
	private static final String TASK_TYPE = "recognition.compliment-reminder";
	private static final String NOTICE_KIND = "COMPLIMENT_REMINDER";

	private final MatchmakingConnections connections;
	private final ActivePlayers accounts;
	private final PlayerBlocks blocks;
	private final CatalogProfileReferences catalog;
	private final ComplimentRepository compliments;
	private final ActivityNotices notices;
	private final TaskQueue tasks;
	private final ObjectMapper json;
	private final Clock clock;

	ComplimentReminder(MatchmakingConnections connections, ActivePlayers accounts, CatalogProfileReferences catalog,
			ComplimentRepository compliments, ActivityNotices notices, PlayerBlocks blocks,
			TaskQueue tasks, ObjectMapper json, Clock clock) {
		this.connections = connections;
		this.accounts = accounts;
		this.blocks = blocks;
		this.catalog = catalog;
		this.compliments = compliments;
		this.notices = notices;
		this.tasks = tasks;
		this.json = json;
		this.clock = clock;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void scheduleReminder(ConnectionAccepted event) {
		var id = event.interactionId();
		tasks.enqueueAt(TASK_TYPE, id.toString(), json.createObjectNode().put("interactionId", id.toString()),
				new TaskOrigin("matchmaking.interaction", id), RecognitionWindow.remindsAt(event.acceptedAt()),
				RecognitionWindow.expiresAt(event.acceptedAt()));
	}

	@Override
	public String taskType() {
		return TASK_TYPE;
	}

	@Override
	@Transactional
	public void handle(UUID taskId, JsonNode payload) {
		var id = UUID.fromString(payload.required("interactionId").stringValue());
		var reference = connections.findConnection(id).orElse(null);
		if (reference == null || !RecognitionWindow.isReminderDue(reference, OffsetDateTime.now(clock))) return;
		var active = accounts.lockActivePlayersForUpdate(reference.initiatorId(), reference.recipientId());
		if (active.size() != 2 || blocks.blockedBetween(reference.initiatorId(), reference.recipientId())) return;
		var current = connections.findConnection(id).orElse(null);
		var now = OffsetDateTime.now(clock);
		if (current == null || !RecognitionWindow.isReminderDue(current, now)) return;
		var categories = catalog.game(current.gameId()).map(game -> compliments.categoryCodes(game, false)).orElse(List.of());
		if (categories.isEmpty()) return;
		var sent = compliments.sentBy(id);
		for (var player : active) {
			if (!sent.contains(player)) {
				notices.record(new Notice(player, NOTICE_KIND, id, null, 0, now, RecognitionWindow.expiresAt(current.acceptedAt())));
			}
		}
	}
}
