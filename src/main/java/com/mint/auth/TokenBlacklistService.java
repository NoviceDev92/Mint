package com.mint.auth;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Manages revoked JWT access tokens using Redis with automatic TTL expiry.
 * Solves the classic stateless JWT revocation problem without hitting PostgreSQL.
 */
@Service
public class TokenBlacklistService {

    private static final String BLACKLIST_PREFIX = "jwt:blacklist:";
    private final StringRedisTemplate redisTemplate;

    public TokenBlacklistService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * Adds an access token to the blacklist with a TTL equal to its remaining lifespan.
     */
    public void blacklistToken(String token, long remainingMs) {
        if (remainingMs > 0) {
            redisTemplate.opsForValue().set(
                    BLACKLIST_PREFIX + token,
                    "revoked",
                    Duration.ofMillis(remainingMs)
            );
        }
    }

    /**
     * Checks if the given access token has been revoked / blacklisted.
     */
    public boolean isBlacklisted(String token) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(BLACKLIST_PREFIX + token));
    }
}

