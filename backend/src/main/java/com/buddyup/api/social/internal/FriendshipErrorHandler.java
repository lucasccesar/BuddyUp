package com.buddyup.api.social.internal;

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

@RestControllerAdvice(assignableTypes = {FriendshipController.class, BlockController.class})
@Order(Ordered.LOWEST_PRECEDENCE)
class FriendshipErrorHandler {

	private static final Logger LOGGER = LoggerFactory.getLogger(FriendshipErrorHandler.class);

	@ExceptionHandler(FriendshipFailure.class)
	ResponseEntity<ProblemDetail> handleFriendshipFailure(FriendshipFailure failure) {
		var problem = ProblemDetail.forStatus(failure.status);
		problem.setProperty("code", failure.code);
		return ResponseEntity.status(failure.status).cacheControl(CacheControl.noStore()).body(problem);
	}

	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class})
	ResponseEntity<ProblemDetail> handleInvalidRequest() {
		return handleFriendshipFailure(FriendshipFailure.invalidRequest());
	}

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<ProblemDetail> handleUnexpectedFailure(RuntimeException failure) {
		LOGGER.error("Unexpected failure in friendships ({})", failure.getClass().getSimpleName());
		return handleFriendshipFailure(new FriendshipFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR"));
	}
}
