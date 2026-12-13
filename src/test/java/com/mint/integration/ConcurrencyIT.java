package com.mint.integration;

import com.mint.account.AccountService;
import com.mint.account.dto.CreateAccountRequest;
import com.mint.common.exception.InsufficientFundsException;
import com.mint.transfer.TransferService;
import com.mint.transfer.dto.TransferRequest;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/**
 * Service layer (TransferService) under contention against real PostgreSQL row locks. The HTTP
 * rate limiter is deliberately not in this path: it would throttle a single user to 10 req/min.
 */
class ConcurrencyIT extends AbstractIntegrationTest {

    private static final int THREADS = 200;
    private static final int ACCOUNTS = 20;
    private static final int TRANSFERS_PER_THREAD = 5;
    private static final BigDecimal OPENING_BALANCE = new BigDecimal("1000.0000");

    @Autowired
    private TransferService transferService;

    @Autowired
    private AccountService accountService;

    @RepeatedTest(20)
    void concurrentOpposingAndHotAccountTransfersConserveMoneyWithoutDeadlocks() throws Exception {
        TestUser owner = registerUser();
        List<UUID> accounts = new ArrayList<>();
        for (int i = 0; i < ACCOUNTS; i++) {
            accounts.add(accountService.createAccount(owner.email(), new CreateAccountRequest("INR", OPENING_BALANCE)).getId());
        }
        UUID hot = accounts.get(0);

        AtomicInteger completed = new AtomicInteger();
        AtomicInteger insufficient = new AtomicInteger();
        Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<?>> futures = new ArrayList<>();

        for (int t = 0; t < THREADS; t++) {
            final int thread = t;
            futures.add(pool.submit(() -> {
                ready.countDown();
                await(start);
                ThreadLocalRandom random = ThreadLocalRandom.current();
                for (int n = 0; n < TRANSFERS_PER_THREAD; n++) {
                    UUID[] pair = pick(thread, n, accounts, hot, random);
                    BigDecimal amount = BigDecimal.valueOf(1 + random.nextInt(20_000), 2);
                    try {
                        transferService.executeTransfer(owner.email(), UUID.randomUUID(),
                                new TransferRequest(pair[0], pair[1], amount, "INR"));
                        completed.incrementAndGet();
                    } catch (InsufficientFundsException e) {
                        insufficient.incrementAndGet();
                    } catch (Throwable e) {
                        unexpected.add(e);
                    }
                }
            }));
        }

        ready.await(30, TimeUnit.SECONDS);
        start.countDown();
        try {
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } catch (TimeoutException e) {
            fail("Transfers did not finish within 60s: possible deadlock or lock starvation");
        } finally {
            pool.shutdownNow();
        }

        if (!unexpected.isEmpty()) {
            Throwable first = unexpected.peek();
            fail(unexpected.size() + " unexpected failures, first: " + first.getClass().getName() + ": " + first.getMessage(), first);
        }

        Map<String, Object> totals = jdbc.queryForMap("""
                SELECT SUM(balance) AS total, COUNT(*) FILTER (WHERE balance < 0) AS negative
                FROM accounts WHERE user_id = (SELECT id FROM users WHERE email = ?)
                """, owner.email());
        Integer transfers = jdbc.queryForObject("""
                SELECT COUNT(*) FROM transfers t JOIN accounts a ON a.id = t.source_account_id
                WHERE a.user_id = (SELECT id FROM users WHERE email = ?) AND t.status = 'COMPLETED'
                """, Integer.class, owner.email());

        assertThat(completed.get() + insufficient.get()).isEqualTo(THREADS * TRANSFERS_PER_THREAD);
        assertThat(transfers).isEqualTo(completed.get());
        assertThat((BigDecimal) totals.get("total")).isEqualByComparingTo(OPENING_BALANCE.multiply(BigDecimal.valueOf(ACCOUNTS)));
        assertThat(((Number) totals.get("negative")).intValue()).isZero();
        LedgerAssertions.assertGlobalInvariants(jdbc);
        System.out.printf("ConcurrencyIT iteration: completed=%d insufficientFunds=%d unexpected=0%n", completed.get(), insufficient.get());
    }

    /**
     * Threads 0 mod 4 and 1 mod 4 hit the same pair in opposite directions (A->B vs B->A),
     * 2 mod 4 move money in or out of one hot account, 3 mod 4 pick a random pair.
     */
    private static UUID[] pick(int thread, int n, List<UUID> accounts, UUID hot, ThreadLocalRandom random) {
        int pairIndex = (thread / 4 + n) % (ACCOUNTS / 2);
        UUID a = accounts.get(pairIndex * 2);
        UUID b = accounts.get(pairIndex * 2 + 1);
        return switch (thread % 4) {
            case 0 -> new UUID[]{a, b};
            case 1 -> new UUID[]{b, a};
            case 2 -> {
                UUID other = accounts.get(1 + random.nextInt(ACCOUNTS - 1));
                yield n % 2 == 0 ? new UUID[]{hot, other} : new UUID[]{other, hot};
            }
            default -> {
                int x = random.nextInt(ACCOUNTS);
                int y = (x + 1 + random.nextInt(ACCOUNTS - 1)) % ACCOUNTS;
                yield new UUID[]{accounts.get(x), accounts.get(y)};
            }
        };
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
