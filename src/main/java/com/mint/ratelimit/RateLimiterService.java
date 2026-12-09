package com.mint.ratelimit;

import org.springframework.core.io.ClassPathResource;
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

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<List> rateLimitScript;

    public RateLimiterService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.rateLimitScript = new DefaultRedisScript<>();
        this.rateLimitScript.setScriptSource(new ResourceScriptSource(new ClassPathResource("scripts/rate_limiter.lua")));
        this.rateLimitScript.setResultType(List.class);
    }

    public RateLimitResult checkRateLimit(String key, int maxRequests, int windowSeconds) {
        List<Long> result = redisTemplate.execute(
                rateLimitScript,
                Collections.singletonList("ratelimit:" + key),
                String.valueOf(windowSeconds)
        );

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

