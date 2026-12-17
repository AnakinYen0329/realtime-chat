package com.yensf.chat.web;

import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    public ApiException(HttpStatus status, String code, String message) {
        super(message); this.status = status; this.code = code;
    }
    public HttpStatus getStatus() { return status; }
    public String getCode() { return code; }
    public static ApiException badRequest(String m) { return new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", m); }
    public static ApiException unauthorized(String m) { return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", m); }
    public static ApiException forbidden(String m) { return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", m); }
    public static ApiException notFound(String m) { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", m); }
    public static ApiException conflict(String m) { return new ApiException(HttpStatus.CONFLICT, "CONFLICT", m); }
    public static ApiException tooMany(String m) { return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", m); }
}
