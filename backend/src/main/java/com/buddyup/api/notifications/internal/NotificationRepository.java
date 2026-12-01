package com.buddyup.api.notifications.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class NotificationRepository {
	private static final String COLUMNS = """
			id, kind, interaction_id, publication_id, availability_id, created_at, actionable_until, read_at
			""";
	private final JdbcTemplate jdbc;

	NotificationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	boolean insert(UUID recipient, NoticeItem notice, long publicationRevision, Long lifecycleCycle) {
		return jdbc.update("""
				insert into buddyup.activity_notice
				    (id, recipient_id, kind, interaction_id, publication_id, availability_id,
				     publication_revision, lifecycle_cycle, created_at, actionable_until)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) on conflict do nothing
				""", notice.id(), recipient, notice.kind().name(), notice.interactionId(), notice.publicationId(),
				notice.availabilityId(), publicationRevision, lifecycleCycle, notice.createdAt(), notice.actionableUntil()) == 1;
	}

	List<NoticeItem> list(UUID recipient, NoticeCursor cursor, int limit) {
		if (cursor == null) {
			return jdbc.query("""
					select %s from buddyup.activity_notice where recipient_id = ?
					order by created_at desc, id desc limit ?
					""".formatted(COLUMNS), this::item, recipient, limit);
		}
		return jdbc.query("""
				select %s from buddyup.activity_notice where recipient_id = ? and (created_at, id) < (?, ?)
				order by created_at desc, id desc limit ?
				""".formatted(COLUMNS), this::item, recipient, cursor.createdAt(), cursor.id(), limit);
	}

	boolean markRead(UUID recipient, UUID id, OffsetDateTime now) {
		return jdbc.update("""
				update buddyup.activity_notice set read_at = coalesce(read_at, ?) where id = ? and recipient_id = ?
				""", now, id, recipient) == 1;
	}

	StoredNotice find(UUID id) {
		return jdbc.query("""
				select recipient_id, email_sent_at, %s from buddyup.activity_notice where id = ?
				""".formatted(COLUMNS), (row, index) -> new StoredNotice(row.getObject("recipient_id", UUID.class),
				item(row, index), time(row, "email_sent_at")), id).stream().findFirst().orElse(null);
	}

	NoticePreference preference(UUID recipient, NoticeKind kind) {
		return jdbc.query("""
				select kind, push_enabled, email_enabled from buddyup.notification_preference where account_id = ? and kind = ?
				""", this::preference, recipient, kind.name()).stream().findFirst().orElse(NoticePreference.defaults(kind));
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
				time(row, "read_at"));
	}

	private NoticePreference preference(ResultSet row, int index) throws SQLException {
		return new NoticePreference(NoticeKind.valueOf(row.getString("kind")), row.getBoolean("push_enabled"),
				row.getBoolean("email_enabled"));
	}

	private OffsetDateTime time(ResultSet row, String column) throws SQLException {
		return row.getObject(column, OffsetDateTime.class);
	}
}
