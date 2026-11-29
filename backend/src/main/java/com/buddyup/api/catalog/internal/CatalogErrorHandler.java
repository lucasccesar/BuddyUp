package com.buddyup.api.catalog.internal;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = CatalogController.class)
class CatalogErrorHandler {
    @ExceptionHandler(CatalogFailure.class)
    ResponseEntity<ProblemDetail> handleFailure(CatalogFailure failure) {
        ProblemDetail problem = ProblemDetail.forStatus(failure.status);
        problem.setProperty("code", failure.code);
        return ResponseEntity.status(failure.status).body(problem);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> handleTypeMismatch(MethodArgumentTypeMismatchException error) {
        String code = "limit".equals(error.getName()) || "cursor".equals(error.getName())
                ? "INVALID_PAGINATION" : "INVALID_FIELD";
        ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        problem.setProperty("code", code);
        return ResponseEntity.badRequest().body(problem);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleInvalidBody(HttpMessageNotReadableException error) {
        return handleFailure(CatalogFailure.invalidEligibility());
    }
}
