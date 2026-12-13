package com.mint.integration;

import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Bypasses the application entirely (raw SQL via JdbcTemplate) to prove PostgreSQL itself
 * rejects a negative balance, independent of the Java balance check.
 */
class DatabaseConstraintIT extends AbstractIntegrationTest {

    @Test
    void negativeBalanceIsRejectedByCheckConstraint() {
        TestUser user = registerUser();
        UUID account = createAccount(user, "10");

        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET balance = -0.01 WHERE id = ?", account))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .isInstanceOf(PSQLException.class)
                .satisfies(cause -> {
                    PSQLException psql = (PSQLException) cause;
                    assertThat(psql.getSQLState()).isEqualTo("23514");
                    assertThat(psql.getServerErrorMessage().getConstraint()).isEqualTo("chk_accounts_balance_non_negative");
                });
        assertThat(balanceOf(account)).isEqualByComparingTo("10");
    }

    @Test
    void zeroBalanceIsAllowed() {
        TestUser user = registerUser();
        UUID account = createAccount(user, "10");

        int updated = jdbc.update("UPDATE accounts SET balance = 0 WHERE id = ?", account);

        assertThat(updated).isEqualTo(1);
        jdbc.update("UPDATE accounts SET balance = 10 WHERE id = ?", account);
    }
}
