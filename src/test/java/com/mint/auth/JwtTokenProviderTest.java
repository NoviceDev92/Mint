package com.mint.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for JwtTokenProvider.
 * Verifies token generation, claims extraction, and validation without needing a database.
 */
class JwtTokenProviderTest {

    private JwtTokenProvider jwtTokenProvider;
    private final String secret = "test-super-secret-key-that-is-at-least-32-bytes-long-for-testing!";
    private final long validityMs = 60000; // 1 minute

    @BeforeEach
    void setUp() {
        jwtTokenProvider = new JwtTokenProvider(secret, validityMs);
    }

    @Test
    @DisplayName("Should generate valid token and extract email correctly")
    void shouldGenerateAndExtractEmail() {
        UUID userId = UUID.randomUUID();
        String email = "john.doe@example.com";
        String role = "ROLE_USER";

        String token = jwtTokenProvider.generateAccessToken(userId, email, role);

        assertNotNull(token);
        assertTrue(jwtTokenProvider.validateToken(token));
        assertEquals(email, jwtTokenProvider.getEmailFromToken(token));
    }

    @Test
    @DisplayName("Should reject invalid or tampered token")
    void shouldRejectInvalidToken() {
        assertFalse(jwtTokenProvider.validateToken("invalid.token.string"));
    }

    @Test
    @DisplayName("Refuses to start with a missing, short, or previously published signing key")
    void rejectsUnsafeSecrets() {
        assertThrows(IllegalStateException.class, () -> new JwtTokenProvider("", validityMs));
        assertThrows(IllegalStateException.class, () -> new JwtTokenProvider("too-short-key", validityMs));
        assertThrows(IllegalStateException.class, () -> new JwtTokenProvider(
                "super-secret-jwt-key-that-is-at-least-32-bytes-long-for-mint-app", validityMs));
    }

    @Test
    @DisplayName("A token signed with a different key, or tampered with, is rejected")
    void rejectsForgedAndTamperedTokens() {
        JwtTokenProvider attacker = new JwtTokenProvider("attacker-controlled-key-that-is-32-bytes-or-more", validityMs);
        String forged = attacker.generateAccessToken(UUID.randomUUID(), "victim@example.com", "ROLE_ADMIN");
        assertFalse(jwtTokenProvider.validateToken(forged));

        String token = jwtTokenProvider.generateAccessToken(UUID.randomUUID(), "me@example.com", "ROLE_USER");
        String[] parts = token.split("\\.");
        String evilPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"sub\":\"victim@example.com\",\"role\":\"ROLE_ADMIN\",\"exp\":4102444800}".getBytes());
        assertFalse(jwtTokenProvider.validateToken(parts[0] + "." + evilPayload + "." + parts[2]));

        // alg=none: header says "no signature", signature part empty
        String noneHeader = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"alg\":\"none\"}".getBytes());
        assertFalse(jwtTokenProvider.validateToken(noneHeader + "." + evilPayload + "."));
    }
}
