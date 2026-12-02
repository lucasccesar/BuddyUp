package com.buddyup.api.moderation.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = {ModerationController.class, NoShowController.class})
@Order(Ordered.LOWEST_PRECEDENCE)
class ModerationErrorHandler {
	private static final Logger LOGGER = LoggerFactory.getLogger(ModerationErrorHandler.class);

	@ExceptionHandler(ModerationFailure.class)
	ResponseEntity<ProblemDetail> failure(ModerationFailure failure) {
		var problem = ProblemDetail.forStatus(failure.status);
		problem.setProperty("code", failure.code);
		return ResponseEntity.status(failure.status).cacheControl(CacheControl.noStore()).body(problem);
	}

	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class})
	ResponseEntity<ProblemDetail> invalid() {
		return failure(ModerationFailure.invalid());
	}

	@ExceptionHandler(HttpMediaTypeNotSupportedException.class)
	ResponseEntity<ProblemDetail> unsupported() {
		return failure(new ModerationFailure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "INVALID_REQUEST"));
	}

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<ProblemDetail> unexpected(RuntimeException failure) {
		LOGGER.error("Unexpected failure in moderation ({})", failure.getClass().getSimpleName());
		return failure(new ModerationFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR"));
	}
}
