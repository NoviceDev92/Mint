package com.mint.integration;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Double-entry invariants checked directly against PostgreSQL, independent of application code.
 */
public final class LedgerAssertions {

    private LedgerAssertions() {
    }

    /**
     * 1. SUM(CREDIT) - SUM(DEBIT) over all ledger entries is exactly zero.
     * 2. Every account: balance = opening_balance + SUM(credits) - SUM(debits).
     * 3. Total money is conserved: SUM(balance) = SUM(opening_balance).
     * 4. Every completed transfer has exactly one DEBIT on its source and one CREDIT on its
     *    destination, each equal to the transfer amount.
     * 5. No account balance is negative.
     */
    public static void assertGlobalInvariants(JdbcTemplate jdbc) {
        BigDecimal net = jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE -amount END), 0)
                FROM ledger_entries
                """, BigDecimal.class);
        assertThat(net).as("SUM(credits) - SUM(debits)").isEqualByComparingTo(BigDecimal.ZERO);

        List<Map<String, Object>> drifted = jdbc.queryForList("""
                SELECT a.id, a.balance, a.opening_balance,
                       COALESCE(SUM(CASE WHEN e.direction = 'CREDIT' THEN e.amount END), 0) AS credits,
                       COALESCE(SUM(CASE WHEN e.direction = 'DEBIT' THEN e.amount END), 0) AS debits
                FROM accounts a
                LEFT JOIN ledger_entries e ON e.account_id = a.id
                GROUP BY a.id, a.balance, a.opening_balance
                HAVING a.balance <> a.opening_balance
                        + COALESCE(SUM(CASE WHEN e.direction = 'CREDIT' THEN e.amount END), 0)
                        - COALESCE(SUM(CASE WHEN e.direction = 'DEBIT' THEN e.amount END), 0)
                """);
        assertThat(drifted).as("accounts whose balance differs from opening + credits - debits").isEmpty();

        Map<String, Object> totals = jdbc.queryForMap("SELECT SUM(balance) AS balance, SUM(opening_balance) AS opening FROM accounts");
        assertThat((BigDecimal) totals.get("balance")).as("total money conserved")
                .isEqualByComparingTo((BigDecimal) totals.get("opening"));

        List<Map<String, Object>> malformedTransfers = jdbc.queryForList("""
                SELECT t.id
                FROM transfers t
                WHERE t.status = 'COMPLETED'
                  AND ((SELECT COUNT(*) FROM ledger_entries e WHERE e.transfer_id = t.id) <> 2
                    OR NOT EXISTS (SELECT 1 FROM ledger_entries e WHERE e.transfer_id = t.id
                                   AND e.direction = 'DEBIT' AND e.account_id = t.source_account_id AND e.amount = t.amount)
                    OR NOT EXISTS (SELECT 1 FROM ledger_entries e WHERE e.transfer_id = t.id
                                   AND e.direction = 'CREDIT' AND e.account_id = t.destination_account_id AND e.amount = t.amount))
                """);
        assertThat(malformedTransfers).as("transfers without exactly one matching DEBIT and CREDIT").isEmpty();

        Integer negative = jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE balance < 0", Integer.class);
        assertThat(negative).as("negative balances").isZero();
    }
}
