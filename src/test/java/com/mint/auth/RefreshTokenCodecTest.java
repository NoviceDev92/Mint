package com.mint.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RefreshTokenCodecTest {

    @Test
    @DisplayName("New tokens carry 256 bits of randomness and never repeat")
    void newTokensAreLongAndUnique() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            String token = RefreshTokenCodec.newToken();
            assertThat(token).hasSize(43).matches("[A-Za-z0-9_-]+"); // 32 bytes, URL-safe Base64
            assertThat(seen.add(token)).isTrue();
        }
    }

    @Test
    @DisplayName("Stored value is a SHA-256 hex digest, not the token itself")
    void hashIsDeterministicSha256() {
        String token = RefreshTokenCodec.newToken();
        String hash = RefreshTokenCodec.hash(token);

        assertThat(hash).hasSize(64).matches("[0-9a-f]+").isNotEqualTo(token);
        assertThat(RefreshTokenCodec.hash(token)).isEqualTo(hash);
        // Known vector, matching PostgreSQL's encode(sha256('abc'), 'hex') used by migration V6
        assertThat(RefreshTokenCodec.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
