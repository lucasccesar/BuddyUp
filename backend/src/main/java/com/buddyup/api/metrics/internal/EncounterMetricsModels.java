package com.buddyup.api.metrics.internal;

record EncounterMetricTotals(long acceptances, long firstFilledVacancies) {}

class InvalidMetricsPeriod extends RuntimeException {}
