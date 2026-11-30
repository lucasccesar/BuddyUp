package com.buddyup.api.matchmaking.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class SpotInvitationRepository {
	private final JdbcTemplate jdbc;

	SpotInvitationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	SpotInvitation find(UUID id) {
		return jdbc.query("""
				select invite.id, invite.availability_id, invite.inviter_id, invite.recipient_id, invite.publication_id,
				       invite.position_id, invite.status, invite.close_reason, invite.created_at, invite.expires_at,
				       invite.accepted_at, invite.closed_at,
				       md5(jsonb_build_array('games', availability.source_catalog, availability.game_id)::text)::uuid as game_id
				from buddyup.spot_invitation invite
				join buddyup.spot_availability availability on availability.id = invite.availability_id
				where invite.id = ?
				""", SpotInvitationRepository::row, id).stream().findFirst().orElse(null);
	}

	void insert(SpotInvitation invite) {
		jdbc.update("""
				insert into buddyup.spot_invitation
				    (id, availability_id, inviter_id, recipient_id, publication_id, position_id, status, created_at, expires_at)
				values (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)
				""", invite.id(), invite.availabilityId(), invite.inviterId(), invite.recipientId(), invite.publicationId(),
				invite.positionId(), invite.createdAt(), invite.expiresAt());
	}

	void transition(UUID id, InteractionStatus status, String reason, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_invitation set status = ?, close_reason = ?, accepted_at = ?, closed_at = ?
				where id = ? and status = 'PENDING'
				""", status.name(), reason, status == InteractionStatus.ACCEPTED ? now : null,
				status == InteractionStatus.CLOSED ? now : null, id);
	}

	void closeForCancellation(UUID availabilityId, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_invitation set status = 'CLOSED', close_reason = 'AVAILABILITY_CANCELLED', closed_at = ?
				where availability_id = ? and status = 'PENDING' and expires_at > ?
				""", now, availabilityId, now);
	}

	void closeForOtherAcceptance(UUID recipientId, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_invitation set status = 'CLOSED', close_reason = 'OTHER_INVITATION_ACCEPTED', closed_at = ?
				where recipient_id = ? and status = 'PENDING' and expires_at > ?
				""", now, recipientId, now);
	}

	void closeForPublication(UUID publicationId, OffsetDateTime now) {
		jdbc.update("""
				update buddyup.spot_invitation set status = 'CLOSED', close_reason = 'PUBLICATION_CLOSED', closed_at = ?
				where publication_id = ? and status = 'PENDING' and expires_at > ?
				""", now, publicationId, now);
	}

	private static SpotInvitation row(ResultSet row, int index) throws SQLException {
		return new SpotInvitation(row.getObject("id", UUID.class), row.getObject("availability_id", UUID.class),
				row.getObject("game_id", UUID.class), row.getObject("inviter_id", UUID.class),
				row.getObject("recipient_id", UUID.class), row.getObject("publication_id", UUID.class),
				row.getObject("position_id", UUID.class), InteractionStatus.valueOf(row.getString("status")),
				row.getString("close_reason"), row.getObject("created_at", OffsetDateTime.class),
				row.getObject("expires_at", OffsetDateTime.class), row.getObject("accepted_at", OffsetDateTime.class),
				row.getObject("closed_at", OffsetDateTime.class));
	}
}
