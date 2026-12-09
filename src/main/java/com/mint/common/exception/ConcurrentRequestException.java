package com.mint.common.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when another request with the same idempotency key is currently executing.
 * Maps to HTTP 409 Conflict.
 */
public class ConcurrentRequestException extends ApiException {

    public ConcurrentRequestException(String message) {
        super(message, HttpStatus.CONFLICT, "CONCURRENT_REQUEST_IN_PROGRESS");
    }
}
