package com.qirsh.exception;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Every error leaves the API as RFC 9457 problem JSON with a stable {@code code}. */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** The constraints that say an Idempotency-Key was used before. */
    private static final Set<String> KEY_IS_TAKEN =
            Set.of("transfers_idempotency_key_key", "held_transfers_idempotency_key_key");

    @ExceptionHandler
    ResponseEntity<ProblemDetail> handle(ApiException e) {
        var answer = problem(e.getStatus(), e.getCode(), e.getMessage());
        Long seconds = e.getRetryAfterSeconds();
        if (seconds == null) {
            return answer;
        }
        ProblemDetail body = answer.getBody();
        body.setProperty("retryAfterSeconds", seconds);
        return ResponseEntity.status(e.getStatus()).header(HttpHeaders.RETRY_AFTER, seconds.toString()).body(body);
    }

    /** Two requests raced past a check and the database's unique constraint stopped the second. */
    @ExceptionHandler
    ResponseEntity<ProblemDetail> handle(DataIntegrityViolationException e) {
        String constraint = e.getCause() instanceof ConstraintViolationException c ? c.getConstraintName() : null;
        if (constraint != null && KEY_IS_TAKEN.contains(constraint)) {
            return handle(ApiException.idempotencyKeyReused());
        }
        return handle((Exception) e);
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> handle(AuthenticationException e) {
        var body = problem(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Log in to continue.").getBody();
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header(HttpHeaders.WWW_AUTHENTICATE, "Bearer").body(body);
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> handle(AccessDeniedException e) {
        return problem(HttpStatus.FORBIDDEN, "FORBIDDEN", "You don't have access to this.");
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> handle(Exception e) {
        log.error("Unhandled exception", e);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "Something went wrong on our side. Try again.");
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> fields = new TreeMap<>();
        e.getBindingResult().getFieldErrors().forEach(f -> fields.putIfAbsent(f.getField(), f.getDefaultMessage()));
        ProblemDetail body = e.getBody();
        body.setDetail("Some fields need fixing.");
        body.setProperty("code", "VALIDATION_FAILED");
        body.setProperty("fields", fields);
        return handleExceptionInternal(e, body, headers, status, request);
    }

    /** Spring's own exceptions (bad JSON, wrong method, missing header) all pass through here. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception e, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        var response = super.handleExceptionInternal(e, body, headers, status, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem
                && (problem.getProperties() == null || !problem.getProperties().containsKey("code"))) {
            boolean missingKey = e instanceof MissingRequestHeaderException;
            problem.setProperty("code", missingKey ? "MISSING_HEADER" : HttpStatus.valueOf(status.value()).name());
        }
        return response;
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        return ResponseEntity.status(status).body(body);
    }
}
