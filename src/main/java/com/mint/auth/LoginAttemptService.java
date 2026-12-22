package com.mint.auth;

import com.mint.common.exception.AccountLockedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Locale;

/**
 * Per-account lockout against password guessing.
 *
 * The IP rate limit on /login stops one machine from guessing fast. It does not stop a botnet guessing
 * one victim's password from thousands of IPs. This service counts failures per email instead: after
 * {@code maxFailures} failures inside {@code windowSeconds}, that email is locked for
 * {@code lockSeconds}, whichever IP the next attempt comes from.
 *
 * Failures are counted for emails that do not exist too, so a lockout response never reveals whether
 * an account is registered.
 *
 * Tradeoff: an attacker can lock a victim out on purpose. The lock is temporary and short for that
 * reason, and it never blocks password reset or an already-logged-in session.
 */
@Service
public class LoginAttemptService {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);
    private static final String FAILURES_PREFIX = "login:failures:";
    private static final String LOCK_PREFIX = "login:locked:";

    private final StringRedisTemplate redis;
    private final int maxFailures;
    private final long windowSeconds;
    private final long lockSeconds;

    public LoginAttemptService(StringRedisTemplate redis,
                               @Value("${mint.login.max-failures:5}") int maxFailures,
                               @Value("${mint.login.failure-window-seconds:900}") long windowSeconds,
                               @Value("${mint.login.lock-seconds:900}") long lockSeconds) {
        this.redis = redis;
        this.maxFailures = maxFailures;
        this.windowSeconds = windowSeconds;
        this.lockSeconds = lockSeconds;
    }

    /** Throws {@link AccountLockedException} if this email is currently locked. */
    public void assertNotLocked(String email) {
        try {
            Long ttl = redis.getExpire(LOCK_PREFIX + normalize(email));
            if (ttl != null && ttl > 0) {
                throw new AccountLockedException(ttl);
            }
        } catch (DataAccessException e) {
            // Fail open like the IP limiter: an outage must not lock every user out. BCrypt still
            // keeps each guess slow, and the IP limit is a separate layer.
            log.warn("Redis unavailable checking login lock: {}", e.getMessage());
        }
    }

    /** Records a failed login. Returns true if this failure caused the email to be locked. */
    public boolean recordFailure(String email) {
        String key = normalize(email);
        try {
            Long failures = redis.opsForValue().increment(FAILURES_PREFIX + key);
            if (failures != null && failures == 1L) {
                redis.expire(FAILURES_PREFIX + key, Duration.ofSeconds(windowSeconds));
            }
            if (failures != null && failures >= maxFailures) {
                redis.opsForValue().set(LOCK_PREFIX + key, "1", Duration.ofSeconds(lockSeconds));
                redis.delete(FAILURES_PREFIX + key);
                return true;
            }
        } catch (DataAccessException e) {
            log.warn("Redis unavailable recording login failure: {}", e.getMessage());
        }
        return false;
    }

    /** Clears the failure count after a successful login. */
    public void recordSuccess(String email) {
        try {
            redis.delete(FAILURES_PREFIX + normalize(email));
        } catch (DataAccessException e) {
            log.warn("Redis unavailable clearing login failures: {}", e.getMessage());
        }
    }

    public long getLockSeconds() {
        return lockSeconds;
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
