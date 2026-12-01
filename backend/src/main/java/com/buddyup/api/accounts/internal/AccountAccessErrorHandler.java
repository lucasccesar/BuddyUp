package com.buddyup.api.accounts.internal;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(0)
class AccountAccessErrorHandler {
	@ExceptionHandler(RegistrationFailure.class)
	ResponseEntity<ProblemDetail> handleFailure(RegistrationFailure failure, HttpServletRequest request) {
		if (failure.status == HttpStatus.SERVICE_UNAVAILABLE
				&& !request.getServletPath().startsWith("/v1/auth/registration")) {
			failure = RegistrationFailure.accountAccessUnavailable();
		}
		var response = ResponseEntity.status(failure.status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
				.cacheControl(CacheControl.noStore());
		if (failure.retryAfter > 0) {
			response.header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfter));
		}
		var problem = ProblemDetail.forStatus(failure.status);
		problem.setProperty("code", failure.code);
		return response.body(problem);
	}
}
