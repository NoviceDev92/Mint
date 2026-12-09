package com.mint.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RateLimiterServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @InjectMocks
    private RateLimiterService rateLimiterService;

    @Test
    @DisplayName("checkRateLimit allows request when count <= maxLimit")
    void shouldAllowRequestWhenWithinLimit() {
        when(redisTemplate.execute(
                any(DefaultRedisScript.class),
                eq(Collections.singletonList("ratelimit:test-key")),
                eq("60")
        )).thenReturn(List.of(3L, 45L)); // current count 3, TTL 45s

        RateLimiterService.RateLimitResult result = rateLimiterService.checkRateLimit("test-key", 5, 60);

        assertThat(result.allowed()).isTrue();
        assertThat(result.currentCount()).isEqualTo(3L);
        assertThat(result.remaining()).isEqualTo(2L);
        assertThat(result.resetSeconds()).isEqualTo(45L);
    }

    @Test
    @DisplayName("checkRateLimit blocks request when count > maxLimit")
    void shouldBlockRequestWhenExceedingLimit() {
        when(redisTemplate.execute(
                any(DefaultRedisScript.class),
                eq(Collections.singletonList("ratelimit:test-key")),
                eq("60")
        )).thenReturn(List.of(6L, 30L)); // current count 6 (limit is 5)

        RateLimiterService.RateLimitResult result = rateLimiterService.checkRateLimit("test-key", 5, 60);

        assertThat(result.allowed()).isFalse();
        assertThat(result.currentCount()).isEqualTo(6L);
        assertThat(result.remaining()).isEqualTo(0L);
        assertThat(result.resetSeconds()).isEqualTo(30L);
    }
}

