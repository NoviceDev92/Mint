package com.mint.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Manages revoked JWT access tokens using Redis with automatic TTL expiry.
 * Solves the classic stateless JWT revocation problem without hitting PostgreSQL.
 */
@Service
public class TokenBlacklistService {

    private static final Logger log = LoggerFactory.getLogger(TokenBlacklistService.class);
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
    /**
     * Fails open when Redis is unreachable: a revoked access token stays usable for at most its
     * remaining lifetime (15 minutes by default) instead of every authenticated request failing.
     */
    public boolean isBlacklisted(String token) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(BLACKLIST_PREFIX + token));
        } catch (DataAccessException e) {
            log.warn("Redis unavailable checking token blacklist, treating token as not revoked: {}", e.getMessage());
            return false;
        }
    }
}

