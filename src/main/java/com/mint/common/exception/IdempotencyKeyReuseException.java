package com.mint.common.exception;

import org.springframework.http.HttpStatus;

/**
 * Thrown when an Idempotency-Key is reused with a request payload that differs from the original.
 */
public class IdempotencyKeyReuseException extends ApiException {

    public IdempotencyKeyReuseException(String message) {
        super(message, HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED");
    }
}
