package com.mint.integration;

import com.mint.common.exception.InsufficientFundsException;
import com.mint.transfer.TransferService;
import com.mint.transfer.dto.TransferRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the service layer (TransferService) against real PostgreSQL + Redis, then verifies
 * double-entry invariants with raw SQL.
 */
class LedgerInvariantsIT extends AbstractIntegrationTest {

    @Autowired
    private TransferService transferService;

    @Test
    void sequenceOfTransfersKeepsLedgerBalancedAndBalancesReconstructible() {
        TestUser alice = registerUser();
        TestUser bob = registerUser();
        List<UUID> aliceAccounts = List.of(createAccount(alice, "1000.00"), createAccount(alice, "250.50"), createAccount(alice, "0"));
        List<UUID> bobAccounts = List.of(createAccount(bob, "500.0001"), createAccount(bob, "75"));
        Random random = new Random(42);
        int completed = 0;
        int rejected = 0;

        for (int i = 0; i < 60; i++) {
            boolean aliceSends = i % 2 == 0;
            TestUser sender = aliceSends ? alice : bob;
            List<UUID> own = aliceSends ? aliceAccounts : bobAccounts;
            List<UUID> other = aliceSends ? bobAccounts : aliceAccounts;
            UUID source = own.get(random.nextInt(own.size()));
            UUID destination = other.get(random.nextInt(other.size()));
            BigDecimal amount = BigDecimal.valueOf(1 + random.nextInt(40_000), 4);
            try {
                transferService.executeTransfer(sender.email(), UUID.randomUUID(), new TransferRequest(source, destination, amount, "INR"));
                completed++;
            } catch (InsufficientFundsException e) {
                rejected++;
            }
        }

        BigDecimal total = BigDecimal.ZERO;
        for (UUID id : aliceAccounts) {
            total = total.add(balanceOf(id));
        }
        for (UUID id : bobAccounts) {
            total = total.add(balanceOf(id));
        }
        Integer entries = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ledger_entries e JOIN accounts a ON a.id = e.account_id
                WHERE a.user_id IN (SELECT id FROM users WHERE email IN (?, ?))
                """, Integer.class, alice.email(), bob.email());

        assertThat(completed + rejected).isEqualTo(60);
        assertThat(completed).isPositive();
        assertThat(entries).isEqualTo(completed * 2);
        assertThat(total).isEqualByComparingTo("1825.5001");
        LedgerAssertions.assertGlobalInvariants(jdbc);
    }
}
