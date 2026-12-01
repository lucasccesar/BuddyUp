package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.AccountDeleted;
import com.buddyup.api.accounts.AccountSuspended;
import com.buddyup.api.accounts.PlayerGameRemoved;
import com.buddyup.api.social.PlayerBlocked;

@Component
class PlayerEncounterClosure {
	private static final String CLOSE_ENCOUNTERS = """
			with publications as (
			    update buddyup.%1$s_publication set status = 'CLOSED', close_reason = :reason,
			        finished_at = :now, revision = revision + 1
			    where owner_id = :player and (:allGames or (source_catalog = :source and game_id = :game))
			      and (status = 'FULL' or (status = 'OPEN' and expires_at > :now))
			    returning id
			), availabilities as (
			    update buddyup.%1$s_availability set status = 'CLOSED', close_reason = :reason,
			        closed_at = :now, revision = revision + 1
			    where player_id = :player and (:allGames or (source_catalog = :source and game_id = :game))
			      and status = 'ACTIVE' and expires_at > :now
			), pending_applications as (
			    select a.id, p.owner_id from buddyup.%1$s_application a
			    join buddyup.%1$s_publication p on p.id = a.publication_id
			    where (:allGames or (p.source_catalog = :source and p.game_id = :game))
			      and (a.applicant_id = :player or p.id in (select id from publications))
			      and a.status in ('PENDING', 'RECONFIRMATION_REQUIRED')
			      and coalesce(a.expires_at, p.expires_at) > :now
			    order by a.id for update of a
			), applications as (
			    update buddyup.%1$s_application application
			    set status = 'CLOSED', closed_at = :now,
			        close_reason = case when not :allGames then :reason
			                            when pending_applications.owner_id = :player then 'PUBLICATION_CLOSED'
			                            else 'ACTOR_CANCELLED' end
			    from pending_applications where application.id = pending_applications.id
			), pending_invitations as (
			    select i.id, i.inviter_id, i.publication_id from buddyup.%1$s_invitation i
			    join buddyup.%1$s_availability a on a.id = i.availability_id
			    left join buddyup.%1$s_publication p on p.id = i.publication_id
			    where (:allGames or (a.source_catalog = :source and a.game_id = :game))
			      and (i.inviter_id = :player or i.recipient_id = :player)
			      and i.status = 'PENDING' and i.expires_at > :now
			      and not (p.id is not null and p.expires_at < i.expires_at
			               and (p.status = 'EXPIRED' or (p.status = 'OPEN' and p.expires_at <= :now)))
			    order by i.id for update of i
			)
			update buddyup.%1$s_invitation invitation
			set status = 'CLOSED', closed_at = :now,
			    close_reason = case when not :allGames then :reason
			                        when pending_invitations.inviter_id <> :player then 'AVAILABILITY_CANCELLED'
			                        when pending_invitations.publication_id is not null then 'PUBLICATION_CLOSED'
			                        else 'ACTOR_CANCELLED' end
			from pending_invitations where invitation.id = pending_invitations.id
			""";
	private static final String CLOSE_BETWEEN_PLAYERS = """
			with pending_applications as (
			    select a.id from buddyup.%1$s_application a
			    join buddyup.%1$s_publication p on p.id = a.publication_id
			    where ((a.applicant_id = :first and p.owner_id = :second)
			        or (a.applicant_id = :second and p.owner_id = :first))
			      and a.status in (%2$s)
			      and coalesce(a.expires_at, p.expires_at) > :now
			    order by a.id for update of a
			), applications as (
			    update buddyup.%1$s_application a
			    set status = 'CLOSED', closed_at = least(a.closed_at, :now), close_reason = 'PLAYER_BLOCKED'
			    from pending_applications where a.id = pending_applications.id
			), pending_invitations as (
			    select i.id from buddyup.%1$s_invitation i
			    left join buddyup.%1$s_publication p on p.id = i.publication_id
			    where ((i.inviter_id = :first and i.recipient_id = :second)
			        or (i.inviter_id = :second and i.recipient_id = :first))
			      and i.status = 'PENDING' and i.expires_at > :now
			      and not (p.id is not null and p.expires_at < i.expires_at
			               and (p.status = 'EXPIRED' or (p.status = 'OPEN' and p.expires_at <= :now)))
			    order by i.id for update of i
			)
			update buddyup.%1$s_invitation i
			set status = 'CLOSED', closed_at = :now, close_reason = 'PLAYER_BLOCKED'
			from pending_invitations where i.id = pending_invitations.id
			""";
	private final NamedParameterJdbcTemplate jdbc;

	PlayerEncounterClosure(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void closeForRemovedGame(PlayerGameRemoved event) {
		closeEncounters(event.playerId(), event.occurredAt(), "GAME_REMOVED", event.sourceCatalog(), event.gameId());
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void closeForDeletedAccount(AccountDeleted event) {
		closeEncounters(event.playerId(), event.occurredAt(), "ACCOUNT_DELETED", null, null);
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void closeForSuspendedAccount(AccountSuspended event) {
		closeEncounters(event.playerId(), event.occurredAt(), "ACCOUNT_SUSPENDED", null, null);
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void closeForBlockedPair(PlayerBlocked event) {
		var parameters = new MapSqlParameterSource("first", event.blockerId()).addValue("second", event.blockedId())
				.addValue("now", event.occurredAt());
		jdbc.update(CLOSE_BETWEEN_PLAYERS.formatted("spot", "'PENDING', 'RECONFIRMATION_REQUIRED'"), parameters);
		jdbc.update(CLOSE_BETWEEN_PLAYERS.formatted("recruitment", "'PENDING'"), parameters);
	}

	private void closeEncounters(UUID player, OffsetDateTime now, String reason, String source, UUID game) {
		var parameters = new MapSqlParameterSource("player", player).addValue("now", now).addValue("reason", reason)
				.addValue("allGames", game == null).addValue("source", source).addValue("game", game);
		for (var prefix : new String[] {"spot", "recruitment"}) {
			jdbc.update(CLOSE_ENCOUNTERS.formatted(prefix), parameters);
		}
	}
}
