package com.supplychainsentinel.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when a duplicate request conflicts with existing data.
 * Carries HTTP 409 Conflict status for REST responses.
 */
public class ConflictException extends RuntimeException {

    private final HttpStatus status = HttpStatus.CONFLICT;

    public ConflictException(String message) {
        super(message);
    }

    public ConflictException(String message, Throwable cause) {
        super(message, cause);
    }

    public HttpStatus getStatus() {
        return status;
    }
}