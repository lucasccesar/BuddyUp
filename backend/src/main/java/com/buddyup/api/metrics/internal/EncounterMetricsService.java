package com.buddyup.api.metrics.internal;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.accounts.StaffAuthorization;
import com.buddyup.api.accounts.StaffRole;
import com.buddyup.api.matchmaking.ConnectionAccepted.Area;

@Service
class EncounterMetricsService {
	private static final ZoneId REPORTING_ZONE = ZoneId.of("America/Sao_Paulo");

	private final EncounterMetricsRepository metrics;
	private final StaffAuthorization staff;

	EncounterMetricsService(EncounterMetricsRepository metrics, StaffAuthorization staff) {
		this.metrics = metrics;
		this.staff = staff;
	}

	@Transactional(readOnly = true)
	EncounterMetricTotals getEncounterMetrics(UUID actor, LocalDate from, LocalDate to, Area area) {
		staff.requirePermission(actor, StaffRole.OWNER);
		if (!from.isBefore(to) || from.getYear() < 1 || to.getYear() > 9999) throw new InvalidMetricsPeriod();
		return metrics.totals(from.atStartOfDay(REPORTING_ZONE).toOffsetDateTime(),
				to.atStartOfDay(REPORTING_ZONE).toOffsetDateTime(), area, REPORTING_ZONE);
	}
}
