package com.buddyup.api.metrics.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = EncounterMetricsController.class)
@Order(Ordered.LOWEST_PRECEDENCE)
class EncounterMetricsErrorHandler {
	private static final Logger LOGGER = LoggerFactory.getLogger(EncounterMetricsErrorHandler.class);

	@ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
			InvalidMetricsPeriod.class})
	ResponseEntity<ProblemDetail> invalid() {
		return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
	}

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<ProblemDetail> unexpected(RuntimeException failure) {
		LOGGER.error("Unexpected failure in encounter metrics ({})", failure.getClass().getSimpleName());
		return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
	}

	private ResponseEntity<ProblemDetail> problem(HttpStatus status, String code) {
		var detail = ProblemDetail.forStatus(status);
		detail.setProperty("code", code);
		return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(detail);
	}
}
