package com.buddyup.api.chat.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = ChatController.class)
@Order(Ordered.LOWEST_PRECEDENCE)
class ChatErrorHandler {
	private static final Logger LOGGER = LoggerFactory.getLogger(ChatErrorHandler.class);

	@ExceptionHandler(ChatFailure.class)
	ResponseEntity<ProblemDetail> handle(ChatFailure failure) {
		var problem = ProblemDetail.forStatus(failure.status);
		problem.setProperty("code", failure.code);
		return ResponseEntity.status(failure.status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
				.cacheControl(CacheControl.noStore()).body(problem);
	}

	@ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
			MethodArgumentTypeMismatchException.class})
	ResponseEntity<ProblemDetail> invalid() {
		return handle(ChatFailure.invalid());
	}

	@ExceptionHandler(HttpMediaTypeNotSupportedException.class)
	ResponseEntity<ProblemDetail> unsupported() {
		return handle(new ChatFailure(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "INVALID_REQUEST"));
	}

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<ProblemDetail> unexpected(RuntimeException failure) {
		LOGGER.error("Unexpected failure in chat ({})", failure.getClass().getSimpleName());
		return handle(new ChatFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR"));
	}
}
