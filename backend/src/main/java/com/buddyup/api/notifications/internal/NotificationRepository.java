package com.buddyup.api.notifications.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.matchmaking.FriendActivityOpened;

@Repository
class NotificationRepository {
	private static final String COLUMNS = """
			n.id, n.kind, n.interaction_id, n.publication_id, n.availability_id, n.created_at, n.actionable_until, n.read_at,
			n.no_show_case_id
			""";
	private static final String REPRESENTATION = """
			and (? or n.friendship_id is null) and (? or n.no_show_case_id is null)
			""";
	private static final String VISIBLE = """
			and (n.friendship_id is null or exists (
			    select from buddyup.social_accepted_friends f
			    join buddyup.accounts_active_players active on active.id = f.player_id
			    where f.friendship_id = n.friendship_id and f.friend_id = n.recipient_id
			      and not exists (
			          select from buddyup.social_hidden_players hidden
			          where hidden.viewer_id = f.friend_id and hidden.player_id = f.player_id
			      )
			))
			""";
	private static final String CAN_DELIVER = """
			and (n.friendship_id is null or exists (
			    select from buddyup.matchmaking_open_activities a
			    where a.id = coalesce(n.publication_id, n.availability_id) and a.expires_at > ?
			))
			and not exists (
			    select from buddyup.matchmaking_chat_interaction i
			    join buddyup.social_hidden_players hidden
			      on hidden.viewer_id = i.first_player_id and hidden.player_id = i.second_player_id
			    where i.id = n.interaction_id
			)
			and (n.no_show_case_id is null or n.publication_revision = 1 or exists (
			    select from buddyup.moderation_open_no_show_cases active where active.id = n.no_show_case_id
			))
			""";
	private final JdbcTemplate jdbc;

	NotificationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	boolean insert(UUID recipient, NoticeItem notice, long publicationRevision, Long lifecycleCycle) {
		return jdbc.update("""
				insert into buddyup.activity_notice
				    (id, recipient_id, kind, interaction_id, publication_id, availability_id,
				     publication_revision, lifecycle_cycle, created_at, actionable_until, no_show_case_id)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) on conflict do nothing
				""", notice.id(), recipient, notice.kind().name(), notice.interactionId(), notice.publicationId(),
				notice.availabilityId(), publicationRevision, lifecycleCycle, notice.createdAt(), notice.actionableUntil(),
				notice.noShowCaseId()) == 1;
	}

	Map<UUID, UUID> fanOut(FriendActivityOpened event) {
		return jdbc.query("""
				insert into buddyup.activity_notice
				    (id, recipient_id, kind, publication_id, availability_id, publication_revision,
				     lifecycle_cycle, created_at, actionable_until, friendship_id)
				select gen_random_uuid(), f.friend_id, 'FRIEND_ACTIVITY_OPENED', ?, ?, 0, 1, ?, ?, f.friendship_id
				from buddyup.social_accepted_friends f
				join buddyup.accounts_active_players active on active.id = f.friend_id
				where f.player_id = ? and not exists (
				    select from buddyup.social_hidden_players hidden
				    where hidden.viewer_id = f.friend_id and hidden.player_id = f.player_id
				)
				on conflict do nothing
				returning recipient_id, id
				""", (row, index) -> Map.entry(row.getObject("recipient_id", UUID.class), row.getObject("id", UUID.class)),
				event.publicationId(), event.availabilityId(), event.occurredAt(), event.expiresAt(), event.ownerId())
				.stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

	List<NoticeItem> list(UUID recipient, NoticeVisibility visibility, NoticeCursor cursor, int limit) {
		if (cursor == null) {
			return jdbc.query("""
					select %s from buddyup.activity_notice n
					where n.recipient_id = ? %s %s
					order by created_at desc, id desc limit ?
					""".formatted(COLUMNS, REPRESENTATION, VISIBLE), this::item, recipient, visibility.friendActivities(),
					visibility.moderationCases(), limit);
		}
		return jdbc.query("""
				select %s from buddyup.activity_notice n
				where n.recipient_id = ? %s and (n.created_at, n.id) < (?, ?) %s
				order by created_at desc, id desc limit ?
				""".formatted(COLUMNS, REPRESENTATION, VISIBLE), this::item, recipient, visibility.friendActivities(),
				visibility.moderationCases(), cursor.createdAt(), cursor.id(), limit);
	}

	boolean markRead(UUID recipient, UUID id, NoticeVisibility visibility, OffsetDateTime now) {
		return jdbc.update("""
				update buddyup.activity_notice n set read_at = coalesce(n.read_at, ?)
				where n.id = ? and n.recipient_id = ? %s %s
				""".formatted(REPRESENTATION, VISIBLE), now, id, recipient, visibility.friendActivities(),
				visibility.moderationCases()) == 1;
	}

	StoredNotice find(UUID id, NoticeVisibility visibility) {
		return find("", id, visibility.friendActivities(), visibility.moderationCases());
	}

	StoredNotice findForDelivery(UUID id, OffsetDateTime now) {
		return find(CAN_DELIVER, id, true, true, now);
	}

	private StoredNotice find(String filter, Object... parameters) {
		return jdbc.query("""
				select n.recipient_id, n.email_sent_at, %s from buddyup.activity_notice n
				where n.id = ? %s %s %s
				""".formatted(COLUMNS, REPRESENTATION, VISIBLE, filter), (row, index) -> new StoredNotice(
				row.getObject("recipient_id", UUID.class), item(row, index), time(row, "email_sent_at")), parameters)
				.stream().findFirst().orElse(null);
	}

	NoticePreference preference(UUID recipient, NoticeKind kind) {
		return jdbc.query("""
				select kind, push_enabled, email_enabled from buddyup.notification_preference where account_id = ? and kind = ?
				""", this::preference, recipient, kind.name()).stream().findFirst().orElse(NoticePreference.defaults(kind));
	}

	Map<UUID, NoticePreference> preferences(Set<UUID> recipients, NoticeKind kind) {
		return jdbc.query("""
				select account_id, kind, push_enabled, email_enabled
				from buddyup.notification_preference where kind = ? and account_id = any(?)
				""", statement -> {
			statement.setString(1, kind.name());
			statement.setArray(2, statement.getConnection().createArrayOf("uuid", recipients.toArray()));
		}, (row, index) -> Map.entry(row.getObject("account_id", UUID.class), preference(row, index))).stream()
				.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

	Map<NoticeKind, NoticePreference> preferences(UUID recipient) {
		return jdbc.query("""
				select kind, push_enabled, email_enabled from buddyup.notification_preference where account_id = ?
				""", this::preference, recipient).stream().collect(Collectors.toMap(NoticePreference::kind, value -> value));
	}

	void savePreference(UUID recipient, NoticePreference preference) {
		jdbc.update("""
				insert into buddyup.notification_preference (account_id, kind, push_enabled, email_enabled)
				values (?, ?, ?, ?) on conflict (account_id, kind) do update
				set push_enabled = excluded.push_enabled, email_enabled = excluded.email_enabled
				""", recipient, preference.kind().name(), preference.pushEnabled(), preference.emailEnabled());
	}

	String verifiedEmail(UUID recipient) {
		return jdbc.queryForList("select email from buddyup.accounts_notification_email where id = ?", String.class, recipient)
				.stream().findFirst().orElse(null);
	}

	void markEmailSent(UUID notice, OffsetDateTime now) {
		jdbc.update("update buddyup.activity_notice set email_sent_at = ? where id = ? and email_sent_at is null", now, notice);
	}

	void deleteAccountNotifications(UUID recipient) {
		jdbc.update("delete from buddyup.activity_notice where recipient_id = ?", recipient);
		jdbc.update("delete from buddyup.notification_device where account_id = ?", recipient);
		jdbc.update("delete from buddyup.notification_preference where account_id = ?", recipient);
	}

	private NoticeItem item(ResultSet row, int index) throws SQLException {
		return new NoticeItem(row.getObject("id", UUID.class), NoticeKind.valueOf(row.getString("kind")),
				row.getObject("interaction_id", UUID.class), row.getObject("publication_id", UUID.class),
				row.getObject("availability_id", UUID.class), time(row, "created_at"), time(row, "actionable_until"),
				time(row, "read_at"), row.getObject("no_show_case_id", UUID.class));
	}

	private NoticePreference preference(ResultSet row, int index) throws SQLException {
		return new NoticePreference(NoticeKind.valueOf(row.getString("kind")), row.getBoolean("push_enabled"),
				row.getBoolean("email_enabled"));
	}

	private OffsetDateTime time(ResultSet row, String column) throws SQLException {
		return row.getObject(column, OffsetDateTime.class);
	}
}
