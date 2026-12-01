package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class MatchmakingActivityRepository {
	private static final String PUBLICATIONS = """
			select p.id, '%2$s' as kind,
			       case when p.status = 'OPEN' and p.expires_at <= :now then 'EXPIRED' else p.status end as status,
			       case when p.moderation_visibility = 'VISIBLE' and p.close_reason <> 'ACCOUNT_SUSPENDED'
			            then p.close_reason end as close_reason,
			       p.source_catalog, p.game_id, p.created_at, p.expires_at,
			       case when p.status <> 'OPEN' then coalesce(p.finished_at, least(p.expires_at, :now))
			            when p.expires_at <= :now then p.expires_at end as finished_at
			from buddyup.%1$s_publication p where p.owner_id = :viewer
			""";
	private static final String AVAILABILITIES = """
			select a.id, '%2$s' as kind,
			       case when a.status = 'ACTIVE' and a.expires_at <= :now then 'EXPIRED' else a.status end as status,
			       case when a.close_reason <> 'ACCOUNT_SUSPENDED' then a.close_reason end as close_reason,
			       a.source_catalog, a.game_id, a.created_at, a.expires_at,
			       case when a.status = 'CLOSED' then a.closed_at
			            when a.status = 'EXPIRED' or a.expires_at <= :now then a.expires_at end as finished_at
			from buddyup.%1$s_availability a where a.player_id = :viewer
			""";
	private static final String APPLICATIONS = """
			select a.id, '%2$s' as kind,
			       case when a.status in ('PENDING', 'RECONFIRMATION_REQUIRED') and deadline.expires_at <= :now
			            then 'EXPIRED' else a.status end as status,
			       nullif(a.close_reason, 'PLAYER_BLOCKED') as close_reason,
			       p.source_catalog, p.game_id, a.created_at, deadline.expires_at,
			       case when a.status = 'ACCEPTED' then coalesce(a.accepted_at, a.created_at)
			            when a.status in ('CLOSED', 'DECLINED', 'CANCELLED') then coalesce(a.closed_at, least(deadline.expires_at, :now))
			            when a.status = 'EXPIRED' or deadline.expires_at <= :now then deadline.expires_at end as finished_at
			from (
			    select candidate.id from buddyup.%1$s_application candidate where candidate.applicant_id = :viewer
			    union all
			    select candidate.id from buddyup.%1$s_publication owned
			    join buddyup.%1$s_application candidate on candidate.publication_id = owned.id
			    where owned.owner_id = :viewer and candidate.applicant_id <> :viewer
			) related
			join buddyup.%1$s_application a on a.id = related.id
			join buddyup.%1$s_publication p on p.id = a.publication_id
			cross join lateral (select coalesce(a.expires_at, p.expires_at) as expires_at) deadline
			""";
	private static final String INVITATIONS = """
			select i.id, '%2$s' as kind,
			       case when linked.finished_at is not null then 'CLOSED'
			            when i.status = 'PENDING' and i.expires_at <= :now then 'EXPIRED' else i.status end as status,
			       case when linked.finished_at is not null then 'PUBLICATION_CLOSED'
			            else nullif(i.close_reason, 'PLAYER_BLOCKED') end as close_reason,
			       a.source_catalog, a.game_id, i.created_at, i.expires_at,
			       case when i.status = 'ACCEPTED' then i.accepted_at
			            when i.status in ('CLOSED', 'DECLINED', 'CANCELLED') then coalesce(i.closed_at, least(i.expires_at, :now))
			            when linked.finished_at is not null then linked.finished_at
			            when i.status = 'EXPIRED' or i.expires_at <= :now then i.expires_at end as finished_at
			from buddyup.%1$s_invitation i
			join buddyup.%1$s_availability a on a.id = i.availability_id
			left join buddyup.%1$s_publication p on p.id = i.publication_id
			cross join lateral (
			    select case when i.status = 'PENDING' and p.expires_at < i.expires_at
			                       and (p.status = 'EXPIRED' or (p.status = 'OPEN' and p.expires_at <= :now))
			                then p.expires_at end as finished_at
			) linked
			where i.inviter_id = :viewer or i.recipient_id = :viewer
			""";
	private static final String ACTIVITIES = String.join("union all\n",
			PUBLICATIONS.formatted("spot", "SPOT_GROUP"), PUBLICATIONS.formatted("recruitment", "RECURRING_RECRUITMENT"),
			AVAILABILITIES.formatted("spot", "SPOT_PLAYER"), AVAILABILITIES.formatted("recruitment", "RECURRING_PLAYER"),
			APPLICATIONS.formatted("spot", "SPOT_APPLICATION"), APPLICATIONS.formatted("recruitment", "RECURRING_APPLICATION"),
			INVITATIONS.formatted("spot", "SPOT_INVITATION"), INVITATIONS.formatted("recruitment", "RECURRING_INVITATION"));

	private final NamedParameterJdbcTemplate jdbc;

	MatchmakingActivityRepository(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	List<MatchmakingActivity> list(UUID viewer, MatchmakingCursor cursor, int fetch, OffsetDateTime now) {
		var parameters = new MapSqlParameterSource().addValue("viewer", viewer).addValue("now", now)
				.addValue("since", now.minusDays(7)).addValue("fetch", fetch);
		String cursorFilter = "";
		if (cursor != null) {
			cursorFilter = """
					and (coalesce(finished_at, created_at), kind, id) < (:cursorTime, :cursorKind, :cursorId)
					""";
			parameters.addValue("cursorTime", cursor.time()).addValue("cursorKind", cursor.kind()).addValue("cursorId", cursor.id());
		}
		return jdbc.query("""
				with related as (
				""" + ACTIVITIES + """
				)
				select id, kind, status, close_reason,
				       md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid as game_id,
				       created_at, expires_at, finished_at
				from related where (finished_at is null or finished_at > :since)
				""" + cursorFilter + """
				order by coalesce(finished_at, created_at) desc, kind desc, id desc limit :fetch
				""", parameters, (row, index) -> new MatchmakingActivity(row.getObject("id", UUID.class), row.getString("kind"),
						row.getString("status"), row.getString("close_reason"), row.getObject("game_id", UUID.class),
						row.getObject("created_at", OffsetDateTime.class), row.getObject("expires_at", OffsetDateTime.class),
						row.getObject("finished_at", OffsetDateTime.class)));
	}
}
