package com.buddyup.api.observability;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

@Component
@Profile("observability")
class HttpFailureLogging implements ObservationHandler<ServerRequestObservationContext> {
	private static final Logger LOG = LoggerFactory.getLogger(HttpFailureLogging.class);

	@Override
	public boolean supportsContext(Observation.Context context) {
		return context instanceof ServerRequestObservationContext;
	}

	@Override
	public void onStop(ServerRequestObservationContext context) {
		int status = context.getResponse().getStatus();
		if (status < 500 && (status >= 400 || context.getError() == null)) return;

		String route = context.getPathPattern();
		LOG.atWarn()
				.addKeyValue("event_name", "http_request_failed")
				.addKeyValue("http_route", route == null ? "UNKNOWN" : route)
				.addKeyValue("http_status_code", status >= 500 ? status : 500)
				.log("HTTP request failed");
	}
}
