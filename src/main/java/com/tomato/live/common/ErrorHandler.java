package com.tomato.live.common;

import java.sql.SQLException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** One place that decides what every error looks like. */
@RestControllerAdvice
class ErrorHandler {
    private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

    @ExceptionHandler
    ResponseEntity<ErrorBody> api(ApiException e) {
        return body(e.status, e.code, e.getMessage(), e.details);
    }

    @ExceptionHandler
    ResponseEntity<ErrorBody> invalid(MethodArgumentNotValidException e) {
        List<String> details = e.getBindingResult().getFieldErrors().stream()
                .map(f -> snake(f.getField()) + " " + f.getDefaultMessage()).sorted().toList();
        return body(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Some fields are missing or invalid", details);
    }

    @ExceptionHandler
    ResponseEntity<ErrorBody> unreadable(HttpMessageNotReadableException e) {
        return body(HttpStatus.BAD_REQUEST, "INVALID_JSON", "The body is missing, not valid JSON, or a field has the wrong type", List.of());
    }

    @ExceptionHandler
    ResponseEntity<ErrorBody> header(MissingRequestHeaderException e) {
        return body(HttpStatus.BAD_REQUEST, "MISSING_HEADER", "Header " + e.getHeaderName() + " is required", List.of());
    }

    /** An id in the path that is not a UUID cannot belong to anything we have. */
    @ExceptionHandler
    ResponseEntity<ErrorBody> badId(MethodArgumentTypeMismatchException e) {
        return body(HttpStatus.NOT_FOUND, "NOT_FOUND", "No such " + snake(e.getName()), List.of());
    }

    @ExceptionHandler
    ResponseEntity<ErrorBody> denied(AccessDeniedException e) {
        return body(HttpStatus.FORBIDDEN, "FORBIDDEN", "Your role cannot do this", List.of());
    }

    /** Postgres error codes starting with 22 mean "this value cannot be stored": a zero byte in a text, a number that is too big. */
    @ExceptionHandler
    ResponseEntity<ErrorBody> database(DataAccessException e) {
        if (e.getRootCause() instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().startsWith("22"))
            return body(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "A value contains characters or a size that cannot be stored", List.of());
        return other(e);
    }

    /** The browser closed a live stream. Nobody is left to answer. */
    @ExceptionHandler
    void clientGone(AsyncRequestNotUsableException e) {}

    @ExceptionHandler
    ResponseEntity<ErrorBody> other(Exception e) {
        if (e instanceof ErrorResponse known) {   // Spring's own 404, 405, 415...
            HttpStatus status = HttpStatus.valueOf(known.getStatusCode().value());
            return body(status, status.name(), status.getReasonPhrase(), List.of());
        }
        log.error("Unexpected error", e);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Something went wrong on our side", List.of());
    }

    private static ResponseEntity<ErrorBody> body(HttpStatus status, String code, String message, List<String> details) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(ErrorBody.of(code, message, details));
    }

    private static String snake(String s) {
        return s.replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
    }
}
