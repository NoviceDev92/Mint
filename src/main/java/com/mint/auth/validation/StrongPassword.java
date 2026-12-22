package com.mint.auth.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Password policy following NIST SP 800-63B: length over complexity rules, plus a blocklist of
 * passwords attackers try first. See {@link StrongPasswordValidator}.
 */
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = StrongPasswordValidator.class)
public @interface StrongPassword {

    String message() default "Password must be 10 to 72 bytes long and must not be a common or easily guessed password";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
