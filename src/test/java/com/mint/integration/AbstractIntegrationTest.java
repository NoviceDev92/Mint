package com.mint.integration;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Base class for integration tests: one PostgreSQL 16 and one Redis 7 container per JVM (singleton
 * pattern, started once and shared by every *IT class), wired into a full Spring Boot context on a
 * random port. No database or cache is mocked.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.data.redis.timeout=500ms",
                "spring.data.redis.connect-timeout=500ms",
                // Fixed test-only key; production must supply its own JWT_SECRET
                "mint.jwt.secret=integration-test-only-signing-key-0123456789abcdef",
                // Testcontainers Redis has no password; overrides any REDIS_PASSWORD in a local .env
                "spring.data.redis.password="
        })
@Import(QueryCounter.class)
public abstract class AbstractIntegrationTest {

    protected static final String TEST_PASSWORD = "it-correct-horse-battery";

    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"));

    protected static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @Autowired
    protected TestRestTemplate rest;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected StringRedisTemplate redis;

    @Autowired
    protected ObjectMapper objectMapper;

    /**
     * Use the JDK's java.net.http client. The default HttpURLConnection throws on a 401 to a POST
     * ("cannot retry due to server authentication, in streaming mode"), and Apache HttpClient silently
     * retries 429s after sleeping for Retry-After, which hides rate limiting from the assertions.
     */
    @org.junit.jupiter.api.BeforeEach
    void useJdkHttpClient() {
        rest.getRestTemplate().setRequestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory());
    }

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    protected TestUser registerUser() {
        String email = "it-" + UUID.randomUUID() + "@mint.test";
        Map<String, Object> body = Map.of("email", email, "password", TEST_PASSWORD, "fullName", "IT User");
        ResponseEntity<String> response = rest.postForEntity("/api/v1/auth/register", body, String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return new TestUser(email, json(response).get("accessToken").asText());
    }

    protected UUID createAccount(TestUser user, String initialDeposit) {
        Map<String, Object> body = Map.of("currency", "INR", "initialDeposit", new BigDecimal(initialDeposit));
        ResponseEntity<String> response = rest.exchange("/api/v1/accounts", HttpMethod.POST,
                new HttpEntity<>(body, authHeaders(user)), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return UUID.fromString(json(response).get("id").asText());
    }

    protected ResponseEntity<String> postTransfer(TestUser user, UUID idempotencyKey, UUID source, UUID destination,
                                                  String amount, String currency) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sourceAccountId", source);
        body.put("destinationAccountId", destination);
        body.put("amount", new BigDecimal(amount));
        body.put("currency", currency);
        HttpHeaders headers = authHeaders(user);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey.toString());
        }
        return rest.exchange("/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    protected HttpHeaders authHeaders(TestUser user) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(user.token());
        return headers;
    }

    protected BigDecimal balanceOf(UUID accountId) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, accountId);
    }

    protected JsonNode json(ResponseEntity<String> response) {
        try {
            return objectMapper.reader(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(response.getBody());
        } catch (Exception e) {
            throw new IllegalStateException("Response body is not JSON: " + response.getBody(), e);
        }
    }

    protected record TestUser(String email, String token) {
    }
}
