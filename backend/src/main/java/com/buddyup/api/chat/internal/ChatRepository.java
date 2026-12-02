package com.buddyup.api.chat.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.chat.ChatEvidence.MessageSnapshot;
import com.buddyup.api.matchmaking.ChatInteractionLock.Kind;

@Repository
class ChatRepository {
	private static final String MESSAGE_COLUMNS = """
			id, author_id, position, revision, body, created_at, edited_at, deleted_at
			""";
	private final JdbcTemplate jdbc;

	ChatRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	ChatWindow window(UUID viewer, UUID interaction) {
		return jdbc.query("""
				select w.*, exists (select 1 from buddyup.accounts_active_players where id = ?) as active_viewer
				from buddyup.chat_window w where id = ? and ? in (first_player_id, second_player_id)
				""", (row, index) -> new ChatWindow(Kind.valueOf(row.getString("kind")),
				row.getObject("publication_id", UUID.class), row.getObject("first_player_id", UUID.class),
				row.getObject("second_player_id", UUID.class), timestamp(row, "closes_at"),
				row.getBoolean("blocked"), row.getBoolean("active_viewer")), viewer, interaction, viewer)
				.stream().findFirst().orElseThrow(ChatFailure::notFound);
	}

	List<ChatMessage> messages(UUID interaction, long after, int limit) {
		return jdbc.query("""
				select %s from buddyup.chat_message
				where interaction_id = ? and position > ? order by position limit ?
				""".formatted(MESSAGE_COLUMNS), this::message, interaction, after, limit);
	}

	ChatMessage message(UUID interaction, UUID id) {
		return jdbc.query("""
				select %s from buddyup.chat_message where interaction_id = ? and id = ?
				""".formatted(MESSAGE_COLUMNS), this::message, interaction, id).stream().findFirst().orElse(null);
	}

	long readThrough(UUID interaction, UUID reader) {
		return jdbc.queryForList("""
				select read_through from buddyup.chat_read_position where interaction_id = ? and reader_id = ?
				""", Long.class, interaction, reader).stream().findFirst().orElse(0L);
	}

	boolean advanceReadPosition(UUID interaction, UUID reader, long position) {
		return jdbc.update("""
				insert into buddyup.chat_read_position as stored (interaction_id, reader_id, read_through)
				values (?, ?, ?)
				on conflict (interaction_id, reader_id) do update set read_through = excluded.read_through
				where stored.read_through < excluded.read_through
				""", interaction, reader, position) == 1;
	}

	void lockConversation(UUID interaction) {
		jdbc.update("""
				insert into buddyup.chat_conversation (interaction_id) values (?)
				on conflict (interaction_id) do nothing
				""", interaction);
		if (!lockExistingConversation(interaction)) throw new IllegalStateException("Chat conversation required");
	}

	boolean lockExistingConversation(UUID interaction) {
		return !jdbc.queryForList("""
				select last_change from buddyup.chat_conversation where interaction_id = ? for update
				""", Long.class, interaction).isEmpty();
	}

	long recordChange(UUID interaction, OffsetDateTime now) {
		long position = jdbc.queryForObject("""
				update buddyup.chat_conversation set last_change = last_change + 1 where interaction_id = ?
				returning last_change
				""", Long.class, interaction);
		jdbc.update("""
				insert into buddyup.chat_change (interaction_id, position, occurred_at) values (?, ?, ?)
				""", interaction, position, now);
		return position;
	}

	ChatMessage insert(UUID interaction, UUID author, SendMessage request, long position, OffsetDateTime now) {
		return jdbc.queryForObject("""
				insert into buddyup.chat_message (interaction_id, id, author_id, position, body, created_at)
				values (?, ?, ?, ?, ?, ?) returning %s
				""".formatted(MESSAGE_COLUMNS), this::message, interaction, request.id(), author, position, request.text(), now);
	}

	ChatMessage edit(UUID interaction, UUID id, String text, OffsetDateTime now) {
		return jdbc.queryForObject("""
				update buddyup.chat_message set body = ?, edited_at = ?, revision = revision + 1
				where interaction_id = ? and id = ? returning %s
				""".formatted(MESSAGE_COLUMNS), this::message, text, now, interaction, id);
	}

	void delete(UUID interaction, UUID id, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.chat_message set body = null, deleted_at = ?, revision = revision + 1
				where interaction_id = ? and id = ?
				""", now, interaction, id);
	}

	boolean hide(UUID interaction, UUID id, OffsetDateTime now) {
		return jdbc.update("""
				update buddyup.chat_message
				set moderation_hidden_body = body, body = null, deleted_at = ?, revision = revision + 1
				where interaction_id = ? and id = ? and deleted_at is null
				""", now, interaction, id) == 1;
	}

	UUID preserve(UUID interaction, UUID reporter, ChatMessage message, OffsetDateTime now) {
		jdbc.update("""
				insert into buddyup.chat_message_evidence
				    (id, interaction_id, message_id, reporter_id, author_id, revision, body, message_created_at, captured_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?)
				on conflict (interaction_id, message_id, reporter_id, revision) do nothing
				""", UUID.randomUUID(), interaction, message.id(), reporter, message.authorId(), message.revision(),
				message.text(), message.createdAt(), now);
		return jdbc.queryForObject("""
				select id from buddyup.chat_message_evidence
				where interaction_id = ? and message_id = ? and reporter_id = ? and revision = ?
				""", UUID.class, interaction, message.id(), reporter, message.revision());
	}

	Optional<MessageSnapshot> findPreserved(UUID reporter, UUID interaction, UUID message, long revision) {
		return jdbc.query("""
				select author_id, body, message_created_at, captured_at from buddyup.chat_message_evidence
				where reporter_id = ? and interaction_id = ? and message_id = ? and revision = ?
				""", (row, index) -> new MessageSnapshot(row.getObject("author_id", UUID.class), row.getString("body"),
				timestamp(row, "message_created_at"), timestamp(row, "captured_at")), reporter, interaction, message, revision)
				.stream().findFirst();
	}

	long lastChange(UUID interaction) {
		return jdbc.query("""
				select last_change from buddyup.chat_conversation where interaction_id = ?
				""", (row, index) -> row.getLong(1), interaction).stream().findFirst().orElse(0L);
	}

	List<Long> changes(UUID interaction, long after, OffsetDateTime cutoff, int limit) {
		return jdbc.queryForList("""
				select position from buddyup.chat_change where interaction_id = ? and position > ? and occurred_at > ?
				order by position limit ?
				""", Long.class, interaction, after, cutoff, limit);
	}

	int purgeConversations(OffsetDateTime cutoff) {
		return jdbc.update("""
				with expired as (
				    select c.interaction_id from buddyup.chat_conversation c
				    join lateral (select closes_at from buddyup.chat_window where id = c.interaction_id) w on true
				    where w.closes_at <= ? order by w.closes_at limit 250 for update of c skip locked
				)
				delete from buddyup.chat_conversation c using expired e where c.interaction_id = e.interaction_id
				""", cutoff);
	}

	int purgeChanges(OffsetDateTime cutoff) {
		return jdbc.update("""
				with expired as (
				    select interaction_id, position from buddyup.chat_change
				    where occurred_at <= ? order by occurred_at limit 1000 for update skip locked
				)
				delete from buddyup.chat_change c using expired e
				where c.interaction_id = e.interaction_id and c.position = e.position
				""", cutoff);
	}

	private ChatMessage message(ResultSet row, int index) throws SQLException {
		return new ChatMessage(row.getObject("id", UUID.class), row.getObject("author_id", UUID.class),
				row.getLong("position"), row.getLong("revision"), row.getString("body"),
				timestamp(row, "created_at"), timestamp(row, "edited_at"), timestamp(row, "deleted_at"));
	}

	private OffsetDateTime timestamp(ResultSet row, String column) throws SQLException {
		return row.getObject(column, OffsetDateTime.class);
	}
}
