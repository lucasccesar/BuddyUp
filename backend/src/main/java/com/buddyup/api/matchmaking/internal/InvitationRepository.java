package com.buddyup.api.matchmaking.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class InvitationRepository {
	private final JdbcTemplate jdbc;

	InvitationRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	Invitation find(InvitationKind kind, UUID id) {
		return jdbc.query("""
				select invite.id, invite.availability_id, invite.inviter_id, invite.recipient_id, invite.publication_id,
				       invite.position_id, invite.status, invite.close_reason, invite.created_at, invite.expires_at,
				       invite.accepted_at, invite.closed_at,
				       md5(jsonb_build_array('games', availability.source_catalog, availability.game_id)::text)::uuid as game_id
				from %1$s_invitation invite
				join %1$s_availability availability on availability.id = invite.availability_id
				where invite.id = ?
				""".formatted(prefix(kind)), (row, index) -> invitation(kind, row), id).stream().findFirst().orElse(null);
	}

	void insert(Invitation invite) {
		jdbc.update("""
				insert into %s_invitation
				    (id, availability_id, inviter_id, recipient_id, publication_id, position_id, status, created_at, expires_at)
				values (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)
				""".formatted(prefix(invite.kind())), invite.id(), invite.availabilityId(), invite.inviterId(), invite.recipientId(), invite.publicationId(),
				invite.positionId(), invite.createdAt(), invite.expiresAt());
	}

	void transition(Invitation invite, InteractionStatus status, String reason, OffsetDateTime now) {
		jdbc.update("""
				update %s_invitation set status = ?, close_reason = ?, accepted_at = ?, closed_at = ?
				where id = ? and status = 'PENDING'
				""".formatted(prefix(invite.kind())), status.name(), reason, status == InteractionStatus.ACCEPTED ? now : null,
				status != InteractionStatus.ACCEPTED ? now : null, invite.id());
	}

	void closeForCancellation(Availability item, OffsetDateTime now) {
		var kind = item.kind() == AvailabilityKind.SPOT_PLAYER ? InvitationKind.SPOT : InvitationKind.RECURRING;
		closePending(kind, "availability_id = ?", item.id(), "AVAILABILITY_CANCELLED", now);
	}

	void closeAccepted(Invitation invite, String reason, OffsetDateTime now) {
		jdbc.update("""
				update %s_invitation set status = 'CLOSED', close_reason = ?, closed_at = ?
				where id = ? and status = 'ACCEPTED'
				""".formatted(prefix(invite.kind())), reason, now, invite.id());
	}

	void closeForOtherAcceptance(Invitation accepted, OffsetDateTime now) {
		if (accepted.kind() == InvitationKind.SPOT) {
			closePending(InvitationKind.SPOT, "recipient_id = ?", accepted.recipientId(), "OTHER_INVITATION_ACCEPTED", now);
			return;
		}
		closePending(InvitationKind.RECURRING, """
				availability_id in (
				    select other.id from buddyup.recruitment_availability other
				    join buddyup.recruitment_availability target on other.player_id = target.player_id
				      and other.source_catalog = target.source_catalog and other.game_id = target.game_id
				    where target.id = ?
				)
				""", accepted.availabilityId(), "OTHER_INVITATION_ACCEPTED", now);
	}

	void closeForPublication(PublicationRow publication, OffsetDateTime now) {
		var kind = publication.kind() == PublicationKind.SPOT_GROUP ? InvitationKind.SPOT : InvitationKind.RECURRING;
		closePending(kind, "publication_id = ?", publication.id(), "PUBLICATION_CLOSED", now);
	}

	private void closePending(InvitationKind kind, String scope, UUID id, String reason, OffsetDateTime now) {
		jdbc.update("""
				with pending as (
				    select id from %1$s_invitation where status = 'PENDING' and expires_at > ? and %2$s
				    order by id for update
				)
				update %1$s_invitation set status = 'CLOSED', close_reason = ?, closed_at = ?
				where id in (select id from pending)
				""".formatted(prefix(kind), scope), now, id, reason, now);
	}

	private String prefix(InvitationKind kind) {
		return switch (kind) {
			case SPOT -> "buddyup.spot";
			case RECURRING -> "buddyup.recruitment";
		};
	}

	private Invitation invitation(InvitationKind kind, ResultSet row) throws SQLException {
		return new Invitation(row.getObject("id", UUID.class), kind, row.getObject("availability_id", UUID.class),
				row.getObject("game_id", UUID.class), row.getObject("inviter_id", UUID.class),
				row.getObject("recipient_id", UUID.class), row.getObject("publication_id", UUID.class),
				row.getObject("position_id", UUID.class), InteractionStatus.valueOf(row.getString("status")),
				row.getString("close_reason"), row.getObject("created_at", OffsetDateTime.class),
				row.getObject("expires_at", OffsetDateTime.class), row.getObject("accepted_at", OffsetDateTime.class),
				row.getObject("closed_at", OffsetDateTime.class));
	}
}
