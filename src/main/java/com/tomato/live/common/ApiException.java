package com.tomato.live.common;

import java.util.List;
import org.springframework.http.HttpStatus;

/** Throw this anywhere; ErrorHandler turns it into the standard error JSON. */
public class ApiException extends RuntimeException {
    public final HttpStatus status;
    public final String code;
    public final List<String> details;

    public ApiException(HttpStatus status, String code, String message, List<String> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public static ApiException badRequest(String code, String message) { return of(HttpStatus.BAD_REQUEST, code, message); }
    public static ApiException unauthorized(String code, String message) { return of(HttpStatus.UNAUTHORIZED, code, message); }
    public static ApiException forbidden(String message) { return of(HttpStatus.FORBIDDEN, "FORBIDDEN", message); }
    public static ApiException notFound(String what) { return of(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " not found"); }
    public static ApiException conflict(String code, String message) { return of(HttpStatus.CONFLICT, code, message); }

    private static ApiException of(HttpStatus status, String code, String message) {
        return new ApiException(status, code, message, List.of());
    }
}
