package com.buddyup.api.metrics.internal;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.buddyup.api.matchmaking.ConnectionAccepted;

@Component
class EncounterMetricsRecorder {
	private final EncounterMetricsRepository metrics;

	EncounterMetricsRecorder(EncounterMetricsRepository metrics) {
		this.metrics = metrics;
	}

	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void recordConnectionAccepted(ConnectionAccepted event) {
		if (metrics.recordAcceptance(event) && event.filledVacancy() != null) {
			metrics.recordFirstFill(event);
		}
	}
}
