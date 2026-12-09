package com.mint.account;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mint.account.dto.AccountResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AccountCacheServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private ObjectMapper objectMapper;
    private AccountCacheService accountCacheService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        accountCacheService = new AccountCacheService(redisTemplate, objectMapper);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    @DisplayName("cacheAccount serializes and stores in Redis with 5-minute TTL")
    void shouldCacheAccountSuccessfully() {
        UUID accountId = UUID.randomUUID();
        AccountResponse response = new AccountResponse(
                accountId,
                UUID.randomUUID(),
                "Alice Doe",
                "INR",
                new BigDecimal("1000.0000"),
                false,
                Instant.now()
        );

        accountCacheService.cacheAccount(response);

        verify(valueOperations).set(eq("account:cache:" + accountId), anyString(), eq(Duration.ofMinutes(5)));
    }

    @Test
    @DisplayName("getCachedAccount returns deserialized response when key exists in Redis")
    void shouldReturnCachedAccountWhenPresent() throws Exception {
        UUID accountId = UUID.randomUUID();
        AccountResponse response = new AccountResponse(
                accountId,
                UUID.randomUUID(),
                "Alice Doe",
                "INR",
                new BigDecimal("1000.0000"),
                false,
                Instant.now()
        );
        String json = objectMapper.writeValueAsString(response);

        when(valueOperations.get("account:cache:" + accountId)).thenReturn(json);

        Optional<AccountResponse> cached = accountCacheService.getCachedAccount(accountId);

        assertThat(cached).isPresent();
        assertThat(cached.get().getId()).isEqualTo(accountId);
        assertThat(cached.get().getBalance()).isEqualByComparingTo(new BigDecimal("1000.0000"));
    }

    @Test
    @DisplayName("evictAll removes multiple account cache keys atomically")
    void shouldEvictMultipleKeys() {
        UUID id1 = UUID.randomUUID();
        UUID id2 = UUID.randomUUID();

        accountCacheService.evictAll(List.of(id1, id2));

        verify(redisTemplate).delete(List.of("account:cache:" + id1, "account:cache:" + id2));
    }
}

