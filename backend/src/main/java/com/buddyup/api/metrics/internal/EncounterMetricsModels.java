package com.buddyup.api.metrics.internal;

record EncounterMetricTotals(long acceptances, long firstFilledVacancies, long returningPlayersWithin7Days,
		long returningPlayersWithin30Days) {}

class InvalidMetricsPeriod extends RuntimeException {}
