package com.mint.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TokenBlacklistServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private TokenBlacklistService tokenBlacklistService;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    @DisplayName("blacklistToken stores token in Redis with specified TTL")
    void shouldStoreTokenWithTtl() {
        tokenBlacklistService.blacklistToken("sample-token", 60000L);

        verify(valueOperations).set(
                eq("jwt:blacklist:sample-token"),
                eq("revoked"),
                eq(Duration.ofMillis(60000L))
        );
    }

    @Test
    @DisplayName("isBlacklisted returns true when key exists in Redis")
    void shouldReturnTrueWhenKeyExists() {
        when(redisTemplate.hasKey("jwt:blacklist:sample-token")).thenReturn(true);

        boolean blacklisted = tokenBlacklistService.isBlacklisted("sample-token");

        assertThat(blacklisted).isTrue();
    }

    @Test
    @DisplayName("isBlacklisted returns false when key does not exist")
    void shouldReturnFalseWhenKeyDoesNotExist() {
        when(redisTemplate.hasKey("jwt:blacklist:sample-token")).thenReturn(false);

        boolean blacklisted = tokenBlacklistService.isBlacklisted("sample-token");

        assertThat(blacklisted).isFalse();
    }
}

