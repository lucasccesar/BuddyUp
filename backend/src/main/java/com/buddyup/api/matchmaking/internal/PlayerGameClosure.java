package com.buddyup.api.matchmaking.internal;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.PlayerGameRemoved;

@Component
class PlayerGameClosure {
	private static final String CLOSE_FOR_GAME = """
			with publications as (
			    update buddyup.%1$s_publication set status = 'CLOSED', close_reason = 'GAME_REMOVED',
			        finished_at = :now, revision = revision + 1
			    where owner_id = :player and source_catalog = :source and game_id = :game
			      and (status = 'FULL' or (status = 'OPEN' and expires_at > :now))
			    returning id
			), availabilities as (
			    update buddyup.%1$s_availability set status = 'CLOSED', close_reason = 'GAME_REMOVED',
			        closed_at = :now, revision = revision + 1
			    where player_id = :player and source_catalog = :source and game_id = :game
			      and status = 'ACTIVE' and expires_at > :now
			), pending_applications as (
			    select a.id from buddyup.%1$s_application a
			    join buddyup.%1$s_publication p on p.id = a.publication_id
			    where p.source_catalog = :source and p.game_id = :game
			      and (a.applicant_id = :player or p.id in (select id from publications))
			      and a.status in ('PENDING', 'RECONFIRMATION_REQUIRED')
			      and coalesce(a.expires_at, p.expires_at) > :now
			    order by a.id for update of a
			), applications as (
			    update buddyup.%1$s_application set status = 'CLOSED', close_reason = 'GAME_REMOVED', closed_at = :now
			    where id in (select id from pending_applications)
			), pending_invitations as (
			    select i.id from buddyup.%1$s_invitation i
			    join buddyup.%1$s_availability a on a.id = i.availability_id
			    left join buddyup.%1$s_publication p on p.id = i.publication_id
			    where a.source_catalog = :source and a.game_id = :game
			      and (i.inviter_id = :player or i.recipient_id = :player)
			      and i.status = 'PENDING' and i.expires_at > :now
			      and not (p.id is not null and p.expires_at < i.expires_at
			               and (p.status = 'EXPIRED' or (p.status = 'OPEN' and p.expires_at <= :now)))
			    order by i.id for update of i
			)
			update buddyup.%1$s_invitation set status = 'CLOSED', close_reason = 'GAME_REMOVED', closed_at = :now
			where id in (select id from pending_invitations)
			""";
	private final NamedParameterJdbcTemplate jdbc;

	PlayerGameClosure(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void closeForRemovedGame(PlayerGameRemoved event) {
		var parameters = new MapSqlParameterSource().addValue("player", event.playerId())
				.addValue("source", event.sourceCatalog()).addValue("game", event.gameId()).addValue("now", event.occurredAt());
		for (var prefix : new String[] {"spot", "recruitment"}) {
			jdbc.update(CLOSE_FOR_GAME.formatted(prefix), parameters);
		}
	}
}
