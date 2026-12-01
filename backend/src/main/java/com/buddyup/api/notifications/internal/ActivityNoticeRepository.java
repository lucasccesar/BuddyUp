package com.buddyup.api.notifications.internal;

import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.matchmaking.SpotActivityNoticeRequested;
import com.buddyup.api.notifications.ActivityNotices;

@Component
class ActivityNoticeRepository implements ActivityNotices {
	private final JdbcTemplate jdbc;

	ActivityNoticeRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordSpotNotice(SpotActivityNoticeRequested notice) {
		record(new Notice(notice.recipientId(), notice.kind().name(), notice.interactionId(), notice.publicationId(),
				notice.publicationRevision(), notice.occurredAt(), notice.actionableUntil()));
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void record(Notice notice) {
		jdbc.update("""
				insert into buddyup.activity_notice
				    (id, recipient_id, kind, interaction_id, publication_id, publication_revision, created_at, actionable_until)
				values (?, ?, ?, ?, ?, ?, ?, ?)
				on conflict on constraint uq_activity_notice_recipient_kind_cycle do nothing
				""", UUID.randomUUID(), notice.recipientId(), notice.kind(), notice.interactionId(), notice.publicationId(),
				notice.publicationRevision(), notice.occurredAt(), notice.actionableUntil());
	}
}
