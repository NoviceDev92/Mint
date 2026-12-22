package com.mint.common.exception;

import org.springframework.http.HttpStatus;

public class RateLimitExceededException extends ApiException {

    private final long retryAfterSeconds;

    public RateLimitExceededException(String message, long retryAfterSeconds) {
        this(message, retryAfterSeconds, "RATE_LIMIT_EXCEEDED");
    }

    protected RateLimitExceededException(String message, long retryAfterSeconds, String errorCode) {
        super(message, HttpStatus.TOO_MANY_REQUESTS, errorCode);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
