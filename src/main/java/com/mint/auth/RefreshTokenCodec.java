package com.mint.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Creates refresh tokens and turns them into the hash that is stored.
 *
 * The database never holds a usable refresh token, only its SHA-256 hash. If the refresh_tokens
 * table leaks, an attacker gets hashes that cannot be sent to /refresh. A plain fast hash (not BCrypt)
 * is right here: the token is 256 random bits, so there is nothing to brute-force, and lookups must
 * stay a single indexed equality match.
 */
final class RefreshTokenCodec {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int TOKEN_BYTES = 32; // 256 bits of entropy

    private RefreshTokenCodec() {
    }

    /** A new opaque token for the client, URL-safe Base64 without padding. */
    static String newToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** The value stored in and looked up from refresh_tokens.token_hash (lowercase hex SHA-256). */
    static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }
}
