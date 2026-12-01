package com.buddyup.api.recognition.internal;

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
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = ComplimentController.class)
@Order(Ordered.LOWEST_PRECEDENCE)
class ComplimentErrorHandler {
	private static final Logger LOGGER = LoggerFactory.getLogger(ComplimentErrorHandler.class);

	@ExceptionHandler(ComplimentFailure.class)
	ResponseEntity<ProblemDetail> handleComplimentFailure(ComplimentFailure failure) {
		var problem = ProblemDetail.forStatus(failure.status);
		problem.setProperty("code", failure.code);
		return ResponseEntity.status(failure.status).cacheControl(CacheControl.noStore()).body(problem);
	}

	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class})
	ResponseEntity<ProblemDetail> handleInvalidRequest() {
		return handleComplimentFailure(ComplimentFailure.invalid());
	}

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<ProblemDetail> handleUnexpectedFailure(RuntimeException failure) {
		LOGGER.error("Unexpected failure in recognition ({})", failure.getClass().getSimpleName());
		return handleComplimentFailure(new ComplimentFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR"));
	}
}
