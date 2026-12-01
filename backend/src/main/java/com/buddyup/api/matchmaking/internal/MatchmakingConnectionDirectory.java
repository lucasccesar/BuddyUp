package com.buddyup.api.matchmaking.internal;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.matchmaking.MatchmakingConnections;

@Repository
class MatchmakingConnectionDirectory implements MatchmakingConnections {
	private static final String APPLICATION = """
			select a.id, a.applicant_id as initiator_id, p.owner_id as recipient_id,
			       p.source_catalog, p.game_id, a.accepted_at, a.status
			from buddyup.%1$s_application a
			join buddyup.%1$s_publication p on p.id = a.publication_id
			where a.id = :id
			""";
	private static final String INVITATION = """
			select i.id, i.inviter_id, i.recipient_id, a.source_catalog, a.game_id, i.accepted_at, i.status
			from buddyup.%1$s_invitation i
			join buddyup.%1$s_availability a on a.id = i.availability_id
			where i.id = :id
			""";
	private static final String CONNECTIONS = String.join("union all\n",
			APPLICATION.formatted("spot"), APPLICATION.formatted("recruitment"),
			INVITATION.formatted("spot"), INVITATION.formatted("recruitment"));

	private final NamedParameterJdbcTemplate jdbc;

	MatchmakingConnectionDirectory(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<Connection> findConnection(UUID id) {
		return jdbc.query("""
				select id, initiator_id, recipient_id, accepted_at, status,
				       md5(jsonb_build_array('games', source_catalog, game_id)::text)::uuid as game_id
				from (
				""" + CONNECTIONS + ") connections", Map.of("id", id),
				(row, index) -> new Connection(row.getObject("id", UUID.class), row.getObject("game_id", UUID.class),
						row.getObject("initiator_id", UUID.class), row.getObject("recipient_id", UUID.class),
						row.getObject("accepted_at", OffsetDateTime.class), "ACCEPTED".equals(row.getString("status"))))
				.stream().findFirst();
	}
}
