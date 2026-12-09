package com.mint.transfer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mint.transfer.dto.TransferResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Two-tier distributed idempotency manager:
 * 1. Redis SETNX lock: Prevents concurrent race conditions when identical requests arrive in parallel.
 * 2. Redis RAM cache: Delivers sub-millisecond responses for subsequent retries without querying PostgreSQL.
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final String LOCK_PREFIX = "idempotency:lock:";
    private static final String RESULT_PREFIX = "idempotency:result:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public IdempotencyService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Checks if a cached TransferResponse exists in Redis.
     */
    public Optional<TransferResponse> getCachedResponse(UUID idempotencyKey) {
        try {
            String cachedJson = redisTemplate.opsForValue().get(RESULT_PREFIX + idempotencyKey);
            if (cachedJson != null && !cachedJson.isBlank()) {
                return Optional.of(objectMapper.readValue(cachedJson, TransferResponse.class));
            }
        } catch (JsonProcessingException e) {
            log.warn("Failed to deserialize cached transfer response for key {}: {}", idempotencyKey, e.getMessage());
        }
        return Optional.empty();
    }

    /**
     * Attempts to acquire an exclusive in-flight lock for this idempotency key.
     * Returns true if lock was acquired, false if a request with this key is already running.
     */
    public boolean acquireLock(UUID idempotencyKey, Duration ttl) {
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(
                LOCK_PREFIX + idempotencyKey,
                "IN_PROGRESS",
                ttl
        );
        return Boolean.TRUE.equals(acquired);
    }

    /**
     * Caches the completed transfer response in Redis RAM for fast retries and releases the lock.
     */
    public void cacheResponseAndReleaseLock(UUID idempotencyKey, TransferResponse response, Duration ttl) {
        try {
            String json = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(RESULT_PREFIX + idempotencyKey, json, ttl);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize transfer response for key {}: {}", idempotencyKey, e.getMessage());
        } finally {
            releaseLock(idempotencyKey);
        }
    }

    /**
     * Releases the in-flight lock (e.g. on execution error).
     */
    public void releaseLock(UUID idempotencyKey) {
        redisTemplate.delete(LOCK_PREFIX + idempotencyKey);
    }
}

