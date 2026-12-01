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

import com.buddyup.api.accounts.ActiveAccountSession.NativeSession;

@Repository
class PushDeliveryRepository {
	private static final String ACTIVE_DEVICES = """
			select d.id, d.account_id, d.session_id, d.push_token
			from buddyup.notification_device d
			join buddyup.accounts_notification_sessions s on s.id = d.session_id and s.account_id = d.account_id
			where d.disabled_at is null and (s.remember_me or s.last_seen_at > ?)
			""";
	private final JdbcTemplate jdbc;

	PushDeliveryRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	UUID register(NativeSession session, String token, OffsetDateTime now) {
		return jdbc.queryForList("""
				insert into buddyup.notification_device as d (id, account_id, session_id, push_token)
				select ?, s.account_id, s.id, ? from buddyup.accounts_notification_sessions s
				where s.id = ? and s.account_id = ? and (s.remember_me or s.last_seen_at > ?)
				on conflict (push_token) do update
				set account_id = excluded.account_id, session_id = excluded.session_id, disabled_at = null
				where d.account_id = excluded.account_id or d.disabled_at is not null or not exists (
				    select 1 from buddyup.accounts_notification_sessions previous
				    where previous.id = d.session_id and (previous.remember_me or previous.last_seen_at > ?)
				)
				returning id
				""", UUID.class, UUID.randomUUID(), token, session.sessionId(), session.accountId(), now.minusHours(24),
				now.minusHours(24)).stream().findFirst().orElse(null);
	}

	void unregister(NativeSession session, UUID deviceId, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.notification_device set disabled_at = ?
				where id = ? and account_id = ? and session_id = ? and disabled_at is null
				""", now, deviceId, session.accountId(), session.sessionId());
	}

	Map<UUID, List<DeviceRegistration>> devices(Set<UUID> accounts, OffsetDateTime now) {
		if (accounts.isEmpty()) return Map.of();
		return jdbc.query(ACTIVE_DEVICES + " and d.account_id = any(?)", statement -> {
			statement.setObject(1, now.minusHours(24));
			statement.setArray(2, statement.getConnection().createArrayOf("uuid", accounts.toArray()));
		}, (row, index) -> Map.entry(row.getObject("account_id", UUID.class), registration(row, index))).stream()
				.collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
	}

	DeviceRegistration activeDevice(UUID account, PushDelivery delivery, OffsetDateTime now) {
		return jdbc.query(ACTIVE_DEVICES + " and d.account_id = ? and d.id = ? and d.session_id = ?", this::registration,
				now.minusHours(24), account, delivery.deviceId(), delivery.sessionId()).stream().findFirst().orElse(null);
	}

	void stage(UUID notice, DeviceRegistration registration) {
		jdbc.update("""
				insert into buddyup.notification_push_delivery (notice_id, device_id, session_id, state)
				values (?, ?, ?, 'PENDING') on conflict do nothing
				""", notice, registration.id(), registration.sessionId());
	}

	PushDelivery find(UUID notice, UUID deviceId) {
		return jdbc.query("""
				select session_id, state, ticket_id from buddyup.notification_push_delivery where notice_id = ? and device_id = ?
				""", (row, index) -> new PushDelivery(notice, deviceId, row.getObject("session_id", UUID.class),
				PushState.valueOf(row.getString("state")), row.getString("ticket_id")), notice, deviceId)
				.stream().findFirst().orElse(null);
	}

	boolean update(PushDelivery delivery, PushState state, String ticket) {
		return jdbc.update("""
				update buddyup.notification_push_delivery set state = ?, ticket_id = ?
				where notice_id = ? and device_id = ? and state = ?
				""", state.name(), ticket, delivery.noticeId(), delivery.deviceId(), delivery.state().name()) == 1;
	}

	void disable(PushDelivery delivery, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.notification_device set disabled_at = ?
				where id = ? and session_id = ? and disabled_at is null
				""", now, delivery.deviceId(), delivery.sessionId());
	}

	private DeviceRegistration registration(ResultSet row, int index) throws SQLException {
		return new DeviceRegistration(row.getObject("id", UUID.class), row.getObject("session_id", UUID.class),
				row.getString("push_token"));
	}
}
