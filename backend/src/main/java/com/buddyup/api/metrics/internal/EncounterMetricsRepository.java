package com.buddyup.api.metrics.internal;

import java.time.OffsetDateTime;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import com.buddyup.api.matchmaking.ConnectionAccepted;
import com.buddyup.api.matchmaking.ConnectionAccepted.Area;

@Repository
class EncounterMetricsRepository {
	private final JdbcTemplate jdbc;
	private final NamedParameterJdbcTemplate named;

	EncounterMetricsRepository(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
		this.jdbc = jdbc;
		this.named = named;
	}

	boolean recordAcceptance(ConnectionAccepted event) {
		return jdbc.update("""
				insert into buddyup.metric_encounter_acceptance
				    (interaction_id, area, accepted_at, initiator_id, recipient_id)
				values (?, ?, ?, ?, ?) on conflict (interaction_id) do nothing
				""", event.interactionId(), event.area().name(), event.acceptedAt(), event.initiatorId(),
				event.recipientId()) == 1;
	}

	void recordFirstFill(ConnectionAccepted event) {
		var vacancy = event.filledVacancy();
		jdbc.update("""
				insert into buddyup.metric_vacancy_first_fill (position_id, slot_number, interaction_id)
				values (?, ?, ?) on conflict (position_id, slot_number) do nothing
				""", vacancy.positionId(), vacancy.slotNumber(), event.interactionId());
	}

	EncounterMetricTotals totals(OffsetDateTime from, OffsetDateTime to, Area area) {
		var parameters = new MapSqlParameterSource("from", from).addValue("to", to);
		String filter = "";
		if (area != null) {
			filter = "and acceptance.area = :area";
			parameters.addValue("area", area.name());
		}
		return named.queryForObject("""
				select count(*) as acceptances, count(fill.interaction_id) as first_filled_vacancies
				from buddyup.metric_encounter_acceptance acceptance
				left join buddyup.metric_vacancy_first_fill fill using (interaction_id)
				where acceptance.accepted_at >= :from and acceptance.accepted_at < :to %s
				""".formatted(filter), parameters, (row, index) -> new EncounterMetricTotals(
				row.getLong("acceptances"), row.getLong("first_filled_vacancies")));
	}
}
