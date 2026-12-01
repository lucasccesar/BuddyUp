package com.buddyup.api.matchmaking.internal;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.matchmaking.ChatInteractionLock;

@Repository
class ChatInteractionDirectory implements ChatInteractionLock {
	private final JdbcTemplate jdbc;

	ChatInteractionDirectory(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void lock(Kind kind, UUID interactionId, UUID publicationId) {
		String publication = switch (kind) {
			case SPOT_APPLICATION, SPOT_INVITATION -> "spot_publication";
			case RECURRING_APPLICATION, RECURRING_INVITATION -> "recruitment_publication";
		};
		String interaction = switch (kind) {
			case SPOT_APPLICATION -> "spot_application";
			case RECURRING_APPLICATION -> "recruitment_application";
			case SPOT_INVITATION -> "spot_invitation";
			case RECURRING_INVITATION -> "recruitment_invitation";
		};
		if (publicationId != null) lockRow(publication, publicationId);
		lockRow(interaction, interactionId);
	}

	private void lockRow(String table, UUID id) {
		jdbc.queryForList("select id from buddyup." + table + " where id = ? for share", UUID.class, id);
	}
}
