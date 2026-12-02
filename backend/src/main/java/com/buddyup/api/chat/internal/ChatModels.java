package com.buddyup.api.chat.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.buddyup.api.matchmaking.ChatInteractionLock.Kind;
import com.fasterxml.jackson.annotation.JsonAnySetter;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

record ChatWindow(Kind kind, UUID publicationId, UUID firstPlayer, UUID secondPlayer, OffsetDateTime closesAt,
		boolean blocked, boolean activeViewer) {
	boolean visibleAt(OffsetDateTime now) {
		return activeViewer && now.isBefore(closesAt.plusMinutes(30));
	}

	boolean writableAt(OffsetDateTime now) {
		return !blocked && now.isBefore(closesAt);
	}
}

record ChatView(UUID interactionId, OffsetDateTime closesAt, OffsetDateTime visibleUntil, boolean writable) {}

record ChatMessage(UUID id, UUID authorId, long position, long revision, String text, OffsetDateTime createdAt,
		OffsetDateTime editedAt, OffsetDateTime deletedAt) {}

record ChatMessagePage(List<ChatMessage> items, Long nextAfter) {}

record ChatReadStatus(long peerReadThrough) {}

record MarkChatRead(@NotNull UUID messageId) {
	@JsonAnySetter
	void rejectUnknownField(String field, Object ignored) {
		throw new IllegalArgumentException("Unknown read status field");
	}
}

record SendMessage(@NotNull UUID id, @NotBlank @JsonDeserialize(using = ChatTextDeserializer.class) String text) {
	@JsonAnySetter
	void rejectUnknownField(String field, Object ignored) {
		throw new IllegalArgumentException("Unknown message field");
	}
}

record EditMessage(@NotBlank @JsonDeserialize(using = ChatTextDeserializer.class) String text) {
	@JsonAnySetter
	void rejectUnknownField(String field, Object ignored) {
		throw new IllegalArgumentException("Unknown message field");
	}
}

class ChatTextDeserializer extends ValueDeserializer<String> {
	@Override
	public String deserialize(JsonParser parser, DeserializationContext context) {
		if (!parser.hasToken(JsonToken.VALUE_STRING)) {
			return context.reportInputMismatch(String.class, "Expected a text message");
		}
		String text = parser.getString();
		if (text.codePointCount(0, text.length()) > 2000 || text.indexOf(0) >= 0) {
			return context.reportInputMismatch(String.class, "Invalid text message");
		}
		return text;
	}
}
