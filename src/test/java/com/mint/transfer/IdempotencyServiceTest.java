package com.mint.transfer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mint.transfer.dto.TransferResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private ObjectMapper objectMapper;
    private IdempotencyService idempotencyService;
    private UUID idempotencyKey;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        idempotencyService = new IdempotencyService(redisTemplate, objectMapper);
        idempotencyKey = UUID.randomUUID();
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    @DisplayName("acquireLock returns true when SETNX succeeds")
    void shouldAcquireLockSuccessfully() {
        when(valueOperations.setIfAbsent(eq("idempotency:lock:" + idempotencyKey), eq("IN_PROGRESS"), any(Duration.class)))
                .thenReturn(true);

        boolean acquired = idempotencyService.acquireLock(idempotencyKey, Duration.ofSeconds(30));

        assertThat(acquired).isTrue();
    }

    @Test
    @DisplayName("acquireLock returns false when lock is already held")
    void shouldFailToAcquireLockWhenAlreadyHeld() {
        when(valueOperations.setIfAbsent(eq("idempotency:lock:" + idempotencyKey), eq("IN_PROGRESS"), any(Duration.class)))
                .thenReturn(false);

        boolean acquired = idempotencyService.acquireLock(idempotencyKey, Duration.ofSeconds(30));

        assertThat(acquired).isFalse();
    }

    @Test
    @DisplayName("cacheResponseAndReleaseLock serializes response and deletes lock")
    void shouldCacheResponseAndReleaseLock() {
        TransferResponse response = new TransferResponse(
                UUID.randomUUID(),
                idempotencyKey,
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("500.0000"),
                "INR",
                TransferStatus.COMPLETED,
                null,
                Instant.now(),
                Instant.now()
        );

        idempotencyService.cacheResponseAndReleaseLock(idempotencyKey, "hash", response, Duration.ofHours(24));

        verify(valueOperations).set(eq("idempotency:result:" + idempotencyKey), anyString(), eq(Duration.ofHours(24)));
        verify(redisTemplate).delete("idempotency:lock:" + idempotencyKey);
    }

    @Test
    @DisplayName("getCachedResponse returns deserialized TransferResponse when present")
    void shouldReturnCachedResponseWhenPresent() throws Exception {
        TransferResponse expected = new TransferResponse(
                UUID.randomUUID(),
                idempotencyKey,
                UUID.randomUUID(),
                UUID.randomUUID(),
                new BigDecimal("500.0000"),
                "INR",
                TransferStatus.COMPLETED,
                null,
                Instant.now(),
                Instant.now()
        );
        String json = objectMapper.writeValueAsString(new IdempotencyService.CachedResult("abc123", expected));

        when(valueOperations.get("idempotency:result:" + idempotencyKey)).thenReturn(json);

        Optional<IdempotencyService.CachedResult> result = idempotencyService.getCachedResponse(idempotencyKey);

        assertThat(result).isPresent();
        assertThat(result.get().requestHash()).isEqualTo("abc123");
        assertThat(result.get().response().getIdempotencyKey()).isEqualTo(idempotencyKey);
        assertThat(result.get().response().getAmount()).isEqualByComparingTo(new BigDecimal("500.0000"));
    }

    @Test
    @DisplayName("Redis outage: reads miss, lock fails open, writes and release are swallowed")
    void shouldFailOpenWhenRedisIsDown() {
        RedisConnectionFailureException down = new RedisConnectionFailureException("down");
        when(valueOperations.get(anyString())).thenThrow(down);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenThrow(down);
        doThrow(down).when(valueOperations).set(anyString(), anyString(), any(Duration.class));
        when(redisTemplate.delete(anyString())).thenThrow(down);

        assertThat(idempotencyService.getCachedResponse(idempotencyKey)).isEmpty();
        assertThat(idempotencyService.acquireLock(idempotencyKey, Duration.ofSeconds(30))).isTrue();
        idempotencyService.cacheResponseAndReleaseLock(idempotencyKey, "hash", null, Duration.ofHours(24));
        idempotencyService.releaseLock(idempotencyKey);
    }
}
