package com.buddyup.api.matchmaking.internal;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.catalog.CatalogModesDisabled;

import tools.jackson.databind.ObjectMapper;

@Component
class CatalogModeClosure {
	private static final String SINGLE_MODE = """
			(values (cast(:source as text), cast(:game as uuid), cast(:mode as uuid)))
			modes("sourceCatalog", "gameId", "modeId")
			""";
	private static final String BULK_MODES = """
			jsonb_to_recordset(cast(:modes as jsonb)) modes("sourceCatalog" text, "gameId" uuid, "modeId" uuid)
			""";
	private static final String CLOSE_AFFECTED = """
			with affected as (
			    select publication.id
			    from buddyup.%1$s_publication publication
			    join %2$s
			      on publication.source_catalog = modes."sourceCatalog"
			     and publication.game_id = modes."gameId" and publication.mode_id = modes."modeId"
			    where publication.status in ('OPEN', 'FULL')
			      and (publication.status = 'FULL' or publication.expires_at > :now)
			    order by publication.id for update of publication
			), closed as (
			    update buddyup.%1$s_publication publication
			    set status = 'CLOSED', close_reason = 'MODE_DISABLED', finished_at = :now, revision = revision + 1
			    from affected where publication.id = affected.id
			    returning publication.id, publication.expires_at
			), applications as (
			    update buddyup.%1$s_application application
			    set status = 'CLOSED', close_reason = 'MODE_DISABLED', closed_at = :now
			    from closed where application.publication_id = closed.id
			      and application.status in ('PENDING', 'RECONFIRMATION_REQUIRED')
			      and coalesce(application.expires_at, closed.expires_at) > :now
			)
			update buddyup.%1$s_invitation invitation
			set status = 'CLOSED', close_reason = 'MODE_DISABLED', closed_at = :now
			from closed where invitation.publication_id = closed.id
			  and invitation.status = 'PENDING' and invitation.expires_at > :now
			""";

	private final NamedParameterJdbcTemplate jdbc;
	private final ObjectMapper json;

	CatalogModeClosure(NamedParameterJdbcTemplate jdbc, ObjectMapper json) {
		this.jdbc = jdbc;
		this.json = json;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void closeAffectedPublications(CatalogModesDisabled event) {
		var parameters = new MapSqlParameterSource("now", event.disabledAt());
		String selectedModes;
		if (event.modes().size() == 1) {
			var mode = event.modes().getFirst();
			selectedModes = SINGLE_MODE;
			parameters.addValue("source", mode.sourceCatalog()).addValue("game", mode.gameId()).addValue("mode", mode.modeId());
		} else {
			selectedModes = BULK_MODES;
			parameters.addValue("modes", json.writeValueAsString(event.modes()));
		}
		for (var prefix : new String[] {"spot", "recruitment"}) {
			jdbc.update(CLOSE_AFFECTED.formatted(prefix, selectedModes), parameters);
		}
	}
}
