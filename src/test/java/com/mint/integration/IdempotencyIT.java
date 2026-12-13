package com.mint.integration;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full HTTP stack. Each test uses a fresh user so the 10 transfers/minute rate limit never interferes.
 */
class IdempotencyIT extends AbstractIntegrationTest {

    @Test
    void sameKeySamePayloadReturnsOriginalAndWritesOnce() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        UUID key = UUID.randomUUID();

        ResponseEntity<String> first = postTransfer(user, key, source, destination, "25.50", "INR");
        ResponseEntity<String> second = postTransfer(user, key, source, destination, "25.5000", "inr");

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(second).get("id").asText()).isEqualTo(json(first).get("id").asText());
        assertWrittenOnce(key);
        assertThat(balanceOf(source)).isEqualByComparingTo("74.50");
        assertThat(balanceOf(destination)).isEqualByComparingTo("25.50");
    }

    @Test
    void sameKeyDifferentPayloadReturnsConflictFromRedisCache() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        UUID key = UUID.randomUUID();

        ResponseEntity<String> first = postTransfer(user, key, source, destination, "10", "INR");
        ResponseEntity<String> reused = postTransfer(user, key, source, destination, "99", "INR");

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(reused).get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertWrittenOnce(key);
        assertThat(balanceOf(source)).isEqualByComparingTo("90");
    }

    @Test
    void sameKeyDifferentPayloadReturnsConflictFromPostgresWhenCacheIsEmpty() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        UUID key = UUID.randomUUID();

        ResponseEntity<String> first = postTransfer(user, key, source, destination, "10", "INR");
        redis.delete("idempotency:result:" + key);
        ResponseEntity<String> reused = postTransfer(user, key, destination, source, "10", "INR");

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(reused).get("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertWrittenOnce(key);
        assertThat(balanceOf(source)).isEqualByComparingTo("90");
    }

    @Test
    void concurrentDuplicatesProduceExactlyOneTransferAndNoServerErrors() throws Exception {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        UUID key = UUID.randomUUID();
        int requests = 8;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>();

        for (int i = 0; i < requests; i++) {
            Callable<ResponseEntity<String>> call = () -> {
                start.await();
                return postTransfer(user, key, source, destination, "40", "INR");
            };
            futures.add(pool.submit(call));
        }
        start.countDown();
        List<ResponseEntity<String>> responses = new ArrayList<>();
        for (Future<ResponseEntity<String>> future : futures) {
            responses.add(future.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();

        List<Integer> statuses = responses.stream().map(r -> r.getStatusCode().value()).toList();
        System.out.println("IdempotencyIT concurrent duplicate statuses: " + statuses);
        assertThat(statuses).allMatch(status -> status == 201 || status == 409);
        assertThat(statuses).contains(201);
        responses.stream().filter(r -> r.getStatusCode().value() == 409)
                .forEach(r -> assertThat(json(r).get("code").asText()).isEqualTo("CONCURRENT_REQUEST_IN_PROGRESS"));
        assertWrittenOnce(key);
        assertThat(balanceOf(source)).isEqualByComparingTo("60");
        assertThat(balanceOf(destination)).isEqualByComparingTo("40");
    }

    private void assertWrittenOnce(UUID key) {
        Integer transfers = jdbc.queryForObject("SELECT COUNT(*) FROM transfers WHERE idempotency_key = ?", Integer.class, key);
        Integer entries = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ledger_entries e JOIN transfers t ON t.id = e.transfer_id
                WHERE t.idempotency_key = ?
                """, Integer.class, key);
        assertThat(transfers).isEqualTo(1);
        assertThat(entries).isEqualTo(2);
    }
}
