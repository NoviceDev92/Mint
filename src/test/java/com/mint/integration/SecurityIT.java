package com.mint.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Attacker's-eye tests over the real HTTP stack, PostgreSQL and Redis. Each test is one attack from
 * docs/security/threat-model.md and asserts that it fails.
 */
class SecurityIT extends AbstractIntegrationTest {

    @BeforeEach
    void clearLoginThrottles() {
        // Every test logs in from 127.0.0.1; reset the per-IP limiter and lockouts so tests stay independent
        for (String pattern : new String[]{"ratelimit:login:*", "login:*"}) {
            Set<String> keys = redis.keys(pattern);
            if (keys != null && !keys.isEmpty()) {
                redis.delete(keys);
            }
        }
    }

    @Test
    @DisplayName("Refresh-token reuse revokes the whole family, and the revocation is actually committed")
    void refreshTokenReuseRevokesFamilyDurably() {
        TestUser user = registerUser();
        String first = login(user.email(), TEST_PASSWORD).get("refreshToken").asText();

        ResponseEntity<String> rotated = refresh(first);
        assertThat(rotated.getStatusCode()).isEqualTo(HttpStatus.OK);
        String second = json(rotated).get("refreshToken").asText();

        // Attacker replays the stolen, already-used token
        assertThat(refresh(first).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // The legitimate newer token must now be dead too. Before the noRollbackFor fix the revocation
        // was rolled back with the exception and this call succeeded.
        assertThat(refresh(second).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Database holds only a SHA-256 hash of refresh tokens")
    void refreshTokensAreHashedAtRest() throws Exception {
        TestUser user = registerUser();
        String refreshToken = login(user.email(), TEST_PASSWORD).get("refreshToken").asText();

        Integer rawMatches = jdbc.queryForObject(
                "SELECT count(*) FROM refresh_tokens WHERE token_hash = ?", Integer.class, refreshToken);
        String sha256 = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(refreshToken.getBytes()));
        Integer hashMatches = jdbc.queryForObject(
                "SELECT count(*) FROM refresh_tokens WHERE token_hash = ?", Integer.class, sha256);

        assertThat(rawMatches).isZero();
        assertThat(hashMatches).isEqualTo(1);
    }

    @Test
    @DisplayName("Logout kills both the access token and the refresh token")
    void logoutRevokesAccessAndRefreshTokens() {
        TestUser user = registerUser();
        JsonNode session = login(user.email(), TEST_PASSWORD);
        String accessToken = session.get("accessToken").asText();
        String refreshToken = session.get("refreshToken").asText();

        HttpHeaders headers = jsonHeaders();
        headers.setBearerAuth(accessToken);
        ResponseEntity<String> logout = rest.exchange("/api/v1/auth/logout", HttpMethod.POST,
                new HttpEntity<>(Map.of("refreshToken", refreshToken), headers), String.class);
        assertThat(logout.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> me = rest.exchange("/api/v1/auth/me", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(refresh(refreshToken).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("Five wrong passwords lock the email, even for the right password")
    void repeatedFailuresLockTheAccount() {
        TestUser user = registerUser();
        for (int i = 0; i < 5; i++) {
            assertThat(loginRaw(user.email(), "wrong-password-" + i, null).getStatusCode())
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        clearIpLimiterOnly(); // isolate the per-account lock from the per-IP limit

        ResponseEntity<String> correct = loginRaw(user.email(), TEST_PASSWORD, null);
        assertThat(correct.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(json(correct).get("code").asText()).isEqualTo("ACCOUNT_LOCKED");
        assertThat(correct.getHeaders().getFirst("Retry-After")).isNotBlank();
    }

    @Test
    @DisplayName("Lockout does not reveal whether an email is registered")
    void lockoutAppliesToUnknownEmailsToo() {
        String ghost = "ghost-" + UUID.randomUUID() + "@mint.test";
        for (int i = 0; i < 5; i++) {
            loginRaw(ghost, "guess-" + i, null);
        }
        clearIpLimiterOnly();

        ResponseEntity<String> next = loginRaw(ghost, "guess-6", null);
        assertThat(next.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(json(next).get("code").asText()).isEqualTo("ACCOUNT_LOCKED");
    }

    @Test
    @DisplayName("Sending a fake X-Forwarded-For on every attempt does not bypass the login rate limit")
    void spoofedForwardedForDoesNotBypassRateLimit() {
        HttpStatus last = null;
        for (int i = 0; i < 6; i++) {
            String randomEmail = "spray-" + UUID.randomUUID() + "@mint.test";
            last = HttpStatus.valueOf(loginRaw(randomEmail, "Password1!", "10.0.0." + i).getStatusCode().value());
        }
        assertThat(last).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    @DisplayName("IDOR/BOLA: changing the account ID in the URL does not expose someone else's account")
    void cannotReadOrDebitAnotherUsersAccount() {
        TestUser victim = registerUser();
        TestUser attacker = registerUser();
        UUID victimAccount = createAccount(victim, "500");
        UUID attackerAccount = createAccount(attacker, "0");

        ResponseEntity<String> read = rest.exchange("/api/v1/accounts/" + victimAccount, HttpMethod.GET,
                new HttpEntity<>(authHeaders(attacker)), String.class);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> statement = rest.exchange("/api/v1/accounts/" + victimAccount + "/entries",
                HttpMethod.GET, new HttpEntity<>(authHeaders(attacker)), String.class);
        assertThat(statement.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> steal = postTransfer(attacker, UUID.randomUUID(), victimAccount, attackerAccount, "500", "INR");
        assertThat(steal.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(balanceOf(victimAccount)).isEqualByComparingTo(new BigDecimal("500"));
    }

    @Test
    @DisplayName("Least privilege: an admin can read but cannot move money out of another user's account")
    void adminCannotDebitOtherUsersAccount() {
        TestUser customer = registerUser();
        TestUser admin = registerUser();
        jdbc.update("UPDATE users SET role = 'ROLE_ADMIN' WHERE email = ?", admin.email());
        UUID customerAccount = createAccount(customer, "500");
        UUID adminAccount = createAccount(admin, "0");

        ResponseEntity<String> read = rest.exchange("/api/v1/accounts/" + customerAccount, HttpMethod.GET,
                new HttpEntity<>(authHeaders(admin)), String.class);
        assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> debit = postTransfer(admin, UUID.randomUUID(), customerAccount, adminAccount, "100", "INR");
        assertThat(debit.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(balanceOf(customerAccount)).isEqualByComparingTo(new BigDecimal("500"));
    }

    @Test
    @DisplayName("Calls without a token get 401, including /auth/me")
    void anonymousCallsAreUnauthorized() {
        assertThat(rest.getForEntity("/api/v1/auth/me", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(rest.getForEntity("/api/v1/accounts/me", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ---------------------------------------------------------------------------------------------

    private JsonNode login(String email, String password) {
        ResponseEntity<String> response = loginRaw(email, password, null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return json(response);
    }

    private ResponseEntity<String> loginRaw(String email, String password, String forwardedFor) {
        HttpHeaders headers = jsonHeaders();
        if (forwardedFor != null) {
            headers.set("X-Forwarded-For", forwardedFor);
        }
        return rest.exchange("/api/v1/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("email", email, "password", password), headers), String.class);
    }

    private ResponseEntity<String> refresh(String refreshToken) {
        return rest.exchange("/api/v1/auth/refresh", HttpMethod.POST,
                new HttpEntity<>(Map.of("refreshToken", refreshToken), jsonHeaders()), String.class);
    }

    private HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private void clearIpLimiterOnly() {
        Set<String> keys = redis.keys("ratelimit:login:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }
}
