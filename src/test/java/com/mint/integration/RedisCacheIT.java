package com.mint.integration;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full HTTP stack. Redis outage is simulated by pausing the Redis container (docker pause), so
 * the established client connection stops responding exactly like an unreachable host.
 */
class RedisCacheIT extends AbstractIntegrationTest {

    @Test
    void cachedReplayExecutesZeroSqlQueries() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        UUID key = UUID.randomUUID();

        QueryCounter.reset();
        ResponseEntity<String> first = postTransfer(user, key, source, destination, "12.34", "INR");
        long firstQueries = QueryCounter.queries();
        long firstConnections = QueryCounter.connections();

        QueryCounter.reset();
        ResponseEntity<String> replay = postTransfer(user, key, source, destination, "12.34", "INR");
        long replayQueries = QueryCounter.queries();
        long replayConnections = QueryCounter.connections();

        System.out.printf("RedisCacheIT SQL counts: first request queries=%d connections=%d, cached replay queries=%d connections=%d%n",
                firstQueries, firstConnections, replayQueries, replayConnections);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(replay).get("id").asText()).isEqualTo(json(first).get("id").asText());
        assertThat(firstQueries).isPositive();
        assertThat(firstConnections).isPositive();
        assertThat(replayQueries).isZero();
        assertThat(replayConnections).isZero();
    }

    @Test
    void flushedRedisFallsBackToPostgres() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        UUID key = UUID.randomUUID();

        ResponseEntity<String> first = postTransfer(user, key, source, destination, "30", "INR");
        flushRedis();
        QueryCounter.reset();
        ResponseEntity<String> replay = postTransfer(user, key, source, destination, "30", "INR");
        long replayQueries = QueryCounter.queries();
        ResponseEntity<String> next = postTransfer(user, UUID.randomUUID(), source, destination, "5", "INR");

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(replay).get("id").asText()).isEqualTo(json(first).get("id").asText());
        assertThat(replayQueries).isPositive();
        assertThat(next.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(countTransfers(key)).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("65");
        assertThat(balanceOf(destination)).isEqualByComparingTo("35");
        LedgerAssertions.assertGlobalInvariants(jdbc);
    }

    @Test
    void unreachableRedisKeepsTransfersCorrectViaPostgres() throws Exception {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        UUID existingKey = UUID.randomUUID();
        ResponseEntity<String> beforeOutage = postTransfer(user, existingKey, source, destination, "10", "INR");
        assertThat(beforeOutage.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        flushRedis();

        List<Integer> duplicateStatuses = new ArrayList<>();
        ResponseEntity<String> replay;
        ResponseEntity<String> fresh;
        ResponseEntity<String> conflict;
        UUID duplicateKey = UUID.randomUUID();
        pauseRedis();
        try {
            replay = postTransfer(user, existingKey, source, destination, "10", "INR");
            fresh = postTransfer(user, UUID.randomUUID(), source, destination, "20", "INR");
            conflict = postTransfer(user, existingKey, source, destination, "11", "INR");

            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(4);
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return postTransfer(user, duplicateKey, source, destination, "7", "INR");
                }));
            }
            start.countDown();
            for (Future<ResponseEntity<String>> future : futures) {
                duplicateStatuses.add(future.get(60, TimeUnit.SECONDS).getStatusCode().value());
            }
            pool.shutdown();
        } finally {
            unpauseRedis();
        }

        System.out.println("RedisCacheIT outage statuses: replay=" + replay.getStatusCode().value()
                + " fresh=" + fresh.getStatusCode().value() + " conflict=" + conflict.getStatusCode().value()
                + " concurrentDuplicates=" + duplicateStatuses);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(replay).get("id").asText()).isEqualTo(json(beforeOutage).get("id").asText());
        assertThat(fresh.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(duplicateStatuses).containsOnly(201);
        assertThat(countTransfers(existingKey)).isEqualTo(1);
        assertThat(countTransfers(duplicateKey)).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("63");
        assertThat(balanceOf(destination)).isEqualByComparingTo("37");
        LedgerAssertions.assertGlobalInvariants(jdbc);
    }

    @Test
    void eleventhTransferInWindowIsRateLimited() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        List<Integer> statuses = new ArrayList<>();

        for (int i = 0; i < 11; i++) {
            statuses.add(postTransfer(user, UUID.randomUUID(), source, destination, "1", "INR").getStatusCode().value());
        }

        assertThat(statuses.subList(0, 10)).containsOnly(201);
        assertThat(statuses.get(10)).isEqualTo(429);
        assertThat(balanceOf(source)).isEqualByComparingTo("90");
    }

    private void flushRedis() {
        try (RedisConnection connection = Objects.requireNonNull(redis.getConnectionFactory()).getConnection()) {
            connection.serverCommands().flushAll();
        }
    }

    private int countTransfers(UUID key) {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) FROM transfers WHERE idempotency_key = ?", Integer.class, key));
    }

    private static void pauseRedis() {
        REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
    }

    private static void unpauseRedis() {
        REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
    }
}
