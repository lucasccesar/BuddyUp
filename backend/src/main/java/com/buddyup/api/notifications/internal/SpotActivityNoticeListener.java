package com.buddyup.api.notifications.internal;

import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.matchmaking.SpotActivityNoticeRequested;

@Component
class SpotActivityNoticeListener {
	private final JdbcTemplate jdbc;

	SpotActivityNoticeListener(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordNotice(SpotActivityNoticeRequested notice) {
		jdbc.update("""
				insert into buddyup.activity_notice
				    (id, recipient_id, kind, interaction_id, publication_id, publication_revision, created_at, actionable_until)
				values (?, ?, ?, ?, ?, ?, ?, ?)
				on conflict on constraint uq_activity_notice_recipient_kind_cycle do nothing
				""", UUID.randomUUID(), notice.recipientId(), notice.kind().name(), notice.interactionId(), notice.publicationId(),
				notice.publicationRevision(), notice.occurredAt(), notice.actionableUntil());
	}
}
