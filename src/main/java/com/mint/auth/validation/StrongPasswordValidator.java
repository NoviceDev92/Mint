package com.mint.auth.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Enforces the registration password policy:
 * <ul>
 *   <li>At least 10 characters. Length is what makes guessing expensive.</li>
 *   <li>At most 72 bytes in UTF-8. BCrypt only reads the first 72 bytes, so anything longer gives a
 *       false sense of strength (and was the trigger for CVE-2025-22228).</li>
 *   <li>Not on the common-password blocklist (security/common-passwords.txt), compared case-insensitively.
 *       These are the passwords credential-stuffing and spraying tools try first.</li>
 *   <li>Not one character repeated ("aaaaaaaaaa").</li>
 * </ul>
 * No "must contain a symbol" rules: NIST SP 800-63B advises against them because they push users
 * towards predictable patterns like "Password1!".
 */
public class StrongPasswordValidator implements ConstraintValidator<StrongPassword, String> {

    public static final int MIN_LENGTH = 10;
    public static final int MAX_BYTES = 72;

    private static final Set<String> COMMON_PASSWORDS = loadBlocklist();

    @Override
    public boolean isValid(String password, ConstraintValidatorContext context) {
        if (password == null) {
            return true; // @NotBlank reports missing passwords
        }
        if (password.length() < MIN_LENGTH) {
            return false;
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return false;
        }
        if (password.chars().distinct().count() == 1) {
            return false;
        }
        return !COMMON_PASSWORDS.contains(password.toLowerCase(Locale.ROOT));
    }

    private static Set<String> loadBlocklist() {
        try (InputStream in = StrongPasswordValidator.class.getResourceAsStream("/security/common-passwords.txt")) {
            if (in == null) {
                throw new IllegalStateException("security/common-passwords.txt is missing from the classpath");
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            return reader.lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .map(line -> line.toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
