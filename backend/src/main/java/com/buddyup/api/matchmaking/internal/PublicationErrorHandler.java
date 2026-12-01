package com.buddyup.api.matchmaking.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = {PublicationController.class, AvailabilityController.class,
		InteractionController.class, MatchmakingQueryController.class})
@Order(Ordered.LOWEST_PRECEDENCE)
class PublicationErrorHandler {
	private static final Logger LOGGER = LoggerFactory.getLogger(PublicationErrorHandler.class);

	@ExceptionHandler(PublicationFailure.class)
	ResponseEntity<ProblemDetail> handlePublicationFailure(PublicationFailure failure) {
		var problem = ProblemDetail.forStatus(failure.status);
		problem.setProperty("code", failure.code);
		if (failure.current != null) problem.setProperty("current", failure.current);
		return ResponseEntity.status(failure.status).cacheControl(CacheControl.noStore()).body(problem);
	}

	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
	ResponseEntity<ProblemDetail> handleInvalidRequest() {
		return handlePublicationFailure(PublicationFailure.invalid());
	}

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<ProblemDetail> handleUnexpectedFailure(RuntimeException failure) {
		LOGGER.error("Unexpected failure in matchmaking ({})", failure.getClass().getSimpleName());
		return handlePublicationFailure(new PublicationFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR"));
	}
}
