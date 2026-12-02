package com.buddyup.api.metrics.internal;

import java.time.OffsetDateTime;
import java.time.ZoneId;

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

	EncounterMetricTotals totals(OffsetDateTime from, OffsetDateTime to, Area area, ZoneId reportingZone) {
		var parameters = new MapSqlParameterSource("from", from).addValue("to", to).addValue("zone", reportingZone.getId());
		String filter = "";
		if (area != null) {
			filter = "and acceptance.area = :area";
			parameters.addValue("area", area.name());
		}
		return named.queryForObject("""
				with period_acceptances as (
				    select interaction_id, accepted_at, initiator_id, recipient_id
				    from buddyup.metric_encounter_acceptance acceptance
				    where accepted_at >= :from and accepted_at < :to %s
				), encounter_totals as (
				    select count(*) as acceptances, count(fill.interaction_id) as first_filled_vacancies
				    from period_acceptances left join buddyup.metric_vacancy_first_fill fill using (interaction_id)
				), first_acceptances as (
				    select participant.player_id, (min(accepted_at) at time zone :zone)::date as first_day
				    from period_acceptances
				    cross join lateral (values (initiator_id), (recipient_id)) as participant(player_id)
				    group by participant.player_id
				), return_windows as (
				    select player_id, (first_day + 1)::timestamp at time zone :zone as start_at,
				           (first_day + 8)::timestamp at time zone :zone as end_7_days,
				           (first_day + 31)::timestamp at time zone :zone as end_30_days
				    from first_acceptances
				), first_returns as materialized (
				    select end_7_days, least(
				        (select min(accepted_at) from buddyup.metric_encounter_acceptance
				         where initiator_id = bounds.player_id and accepted_at >= bounds.start_at
				           and accepted_at < bounds.end_30_days),
				        (select min(accepted_at) from buddyup.metric_encounter_acceptance
				         where recipient_id = bounds.player_id and accepted_at >= bounds.start_at
				           and accepted_at < bounds.end_30_days)
				    ) as returned_at
				    from return_windows as bounds
				), return_totals as (
				    select count(*) filter (where returned_at < end_7_days) as returned_within_7_days,
				           count(returned_at) as returned_within_30_days
				    from first_returns
				)
				select acceptances, first_filled_vacancies, returned_within_7_days, returned_within_30_days
				from encounter_totals cross join return_totals
				""".formatted(filter), parameters, (row, index) -> new EncounterMetricTotals(
				row.getLong("acceptances"), row.getLong("first_filled_vacancies"), row.getLong("returned_within_7_days"),
				row.getLong("returned_within_30_days")));
	}
}
