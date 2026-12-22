package com.mint.auth.validation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The registration password policy: length 10..72 bytes, no blocklisted or single-character passwords.
 */
class StrongPasswordValidatorTest {

    private final StrongPasswordValidator validator = new StrongPasswordValidator();

    @ParameterizedTest
    @ValueSource(strings = {
            "short",                     // under 10 characters
            "abc12345",                  // under 10 characters (old policy accepted this)
            "password123",               // blocklisted
            "PASSWORD123",               // blocklisted, case-insensitive
            "qwertyuiop",                // blocklisted keyboard walk
            "1234567890",                // blocklisted sequence
            "aaaaaaaaaaaa",              // one repeated character
    })
    @DisplayName("Rejects short, common and trivially guessable passwords")
    void rejectsWeakPasswords(String password) {
        assertThat(validator.isValid(password, null)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "correct-horse-battery",
            "Tr0ub4dor&3-staple",
            "my dog eats crayons daily",
    })
    @DisplayName("Accepts long, uncommon passphrases")
    void acceptsStrongPasswords(String password) {
        assertThat(validator.isValid(password, null)).isTrue();
    }

    @org.junit.jupiter.api.Test
    @DisplayName("Rejects passwords over BCrypt's 72-byte limit, counting bytes not characters")
    void rejectsPasswordsOverBcryptLimit() {
        assertThat(validator.isValid("x1".repeat(36), null)).isTrue();   // exactly 72 bytes
        assertThat(validator.isValid("x1".repeat(36) + "y", null)).isFalse(); // 73 bytes
        // 30 characters but 90 bytes in UTF-8: BCrypt would silently drop the end
        assertThat(validator.isValid("パスワード".repeat(6), null)).isFalse();
    }
}
