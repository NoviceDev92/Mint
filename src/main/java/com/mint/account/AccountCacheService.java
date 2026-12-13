package com.mint.account;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mint.account.dto.AccountResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-through and cache-invalidation service for Account entities.
 * Offloads read traffic from PostgreSQL on high-frequency account balance queries.
 */
@Service
public class AccountCacheService {

    private static final Logger log = LoggerFactory.getLogger(AccountCacheService.class);
    private static final String ACCOUNT_CACHE_PREFIX = "account:cache:";
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public AccountCacheService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    public Optional<AccountResponse> getCachedAccount(UUID accountId) {
        try {
            String json = redisTemplate.opsForValue().get(ACCOUNT_CACHE_PREFIX + accountId);
            if (json != null && !json.isBlank()) {
                return Optional.of(objectMapper.readValue(json, AccountResponse.class));
            }
        } catch (JsonProcessingException e) {
            log.warn("Failed to deserialize account cache for {}: {}", accountId, e.getMessage());
        } catch (DataAccessException e) {
            log.warn("Redis unavailable reading account cache for {}, falling back to PostgreSQL: {}", accountId, e.getMessage());
        }
        return Optional.empty();
    }

    public void cacheAccount(AccountResponse accountResponse) {
        try {
            String json = objectMapper.writeValueAsString(accountResponse);
            redisTemplate.opsForValue().set(ACCOUNT_CACHE_PREFIX + accountResponse.getId(), json, DEFAULT_TTL);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize account cache for {}: {}", accountResponse.getId(), e.getMessage());
        } catch (DataAccessException e) {
            log.warn("Redis unavailable caching account {}: {}", accountResponse.getId(), e.getMessage());
        }
    }

    public void evict(UUID accountId) {
        try {
            redisTemplate.delete(ACCOUNT_CACHE_PREFIX + accountId);
        } catch (DataAccessException e) {
            log.warn("Redis unavailable evicting account cache for {}: {}", accountId, e.getMessage());
        }
    }

    public void evictAll(List<UUID> accountIds) {
        List<String> keys = accountIds.stream()
                .map(id -> ACCOUNT_CACHE_PREFIX + id)
                .toList();
        try {
            redisTemplate.delete(keys);
        } catch (DataAccessException e) {
            log.warn("Redis unavailable evicting account cache for {}: {}", accountIds, e.getMessage());
        }
    }
}

