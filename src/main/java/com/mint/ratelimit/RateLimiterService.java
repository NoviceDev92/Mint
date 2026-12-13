package com.mint.ratelimit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

/**
 * Distributed rate limiter using an atomic Redis Lua script.
 * Protects endpoints against brute-force attacks and transaction velocity abuse.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<List> rateLimitScript;

    public RateLimiterService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.rateLimitScript = new DefaultRedisScript<>();
        this.rateLimitScript.setScriptSource(new ResourceScriptSource(new ClassPathResource("scripts/rate_limiter.lua")));
        this.rateLimitScript.setResultType(List.class);
    }

    /**
     * Fails open when Redis is unreachable: rate limiting is abuse protection, not a correctness
     * guarantee, so an outage must not take the ledger down with it.
     */
    public RateLimitResult checkRateLimit(String key, int maxRequests, int windowSeconds) {
        List<Long> result;
        try {
            result = redisTemplate.execute(
                    rateLimitScript,
                    Collections.singletonList("ratelimit:" + key),
                    String.valueOf(windowSeconds)
            );
        } catch (DataAccessException e) {
            log.warn("Redis unavailable for rate limit key {}, allowing request: {}", key, e.getMessage());
            return new RateLimitResult(true, 0, maxRequests, windowSeconds, maxRequests);
        }

        long currentCount = result != null && !result.isEmpty() && result.get(0) != null ? result.get(0) : 1L;
        long ttlSeconds = result != null && result.size() > 1 && result.get(1) != null ? result.get(1) : windowSeconds;

        boolean allowed = currentCount <= maxRequests;
        long remaining = Math.max(0, maxRequests - currentCount);

        return new RateLimitResult(allowed, currentCount, remaining, ttlSeconds, maxRequests);
    }

    public record RateLimitResult(
            boolean allowed,
            long currentCount,
            long remaining,
            long resetSeconds,
            int maxLimit
    ) {}
}

