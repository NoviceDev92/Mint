package com.mint.common.exception;

/**
 * Thrown when an email has too many failed logins in a row and is temporarily locked.
 * Returned as 429 with Retry-After, the same shape as the IP rate limit.
 */
public class AccountLockedException extends RateLimitExceededException {

    public AccountLockedException(long retryAfterSeconds) {
        super("Too many failed login attempts. Try again in " + retryAfterSeconds + " seconds.", retryAfterSeconds, "ACCOUNT_LOCKED");
    }
}
