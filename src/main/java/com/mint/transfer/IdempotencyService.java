package com.mint.transfer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mint.transfer.dto.TransferResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Two-tier distributed idempotency manager:
 * 1. Redis SETNX lock: Prevents concurrent race conditions when identical requests arrive in parallel.
 * 2. Redis RAM cache: Delivers sub-millisecond responses for subsequent retries without querying PostgreSQL.
 *
 * Redis is an optimization, not the source of truth: every operation fails open when Redis is
 * unreachable, and PostgreSQL's unique constraint on idempotency_key remains the final arbiter.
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

    public Optional<CachedResult> getCachedResponse(UUID idempotencyKey) {
        try {
            String cachedJson = redisTemplate.opsForValue().get(RESULT_PREFIX + idempotencyKey);
            if (cachedJson != null && !cachedJson.isBlank()) {
                return Optional.of(objectMapper.readValue(cachedJson, CachedResult.class));
            }
        } catch (JsonProcessingException e) {
            log.warn("Failed to deserialize cached transfer response for key {}: {}", idempotencyKey, e.getMessage());
        } catch (DataAccessException e) {
            log.warn("Redis unavailable reading idempotency cache for key {}, falling back to PostgreSQL: {}",
                    idempotencyKey, e.getMessage());
        }
        return Optional.empty();
    }

    /**
     * Returns true if the in-flight lock was acquired, or if Redis is unreachable (fail-open:
     * the PostgreSQL unique constraint on idempotency_key then serializes duplicates).
     */
    public boolean acquireLock(UUID idempotencyKey, Duration ttl) {
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(LOCK_PREFIX + idempotencyKey, "IN_PROGRESS", ttl);
            return Boolean.TRUE.equals(acquired);
        } catch (DataAccessException e) {
            log.warn("Redis unavailable acquiring idempotency lock for key {}, relying on PostgreSQL unique constraint: {}",
                    idempotencyKey, e.getMessage());
            return true;
        }
    }

    public void cacheResponseAndReleaseLock(UUID idempotencyKey, String requestHash, TransferResponse response, Duration ttl) {
        try {
            String json = objectMapper.writeValueAsString(new CachedResult(requestHash, response));
            redisTemplate.opsForValue().set(RESULT_PREFIX + idempotencyKey, json, ttl);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize transfer response for key {}: {}", idempotencyKey, e.getMessage());
        } catch (DataAccessException e) {
            log.warn("Redis unavailable caching idempotency result for key {}: {}", idempotencyKey, e.getMessage());
        } finally {
            releaseLock(idempotencyKey);
        }
    }

    public void releaseLock(UUID idempotencyKey) {
        try {
            redisTemplate.delete(LOCK_PREFIX + idempotencyKey);
        } catch (DataAccessException e) {
            log.warn("Redis unavailable releasing idempotency lock for key {}: {}", idempotencyKey, e.getMessage());
        }
    }

    public record CachedResult(String requestHash, TransferResponse response) {
    }
}
