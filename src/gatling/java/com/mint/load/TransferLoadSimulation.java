package com.mint.load;

import io.gatling.javaapi.core.ChainBuilder;
import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;

import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;

import static io.gatling.javaapi.core.CoreDsl.*;
import static io.gatling.javaapi.http.HttpDsl.http;
import static io.gatling.javaapi.http.HttpDsl.status;

/**
 * 50 virtual users, each owning 20 of the 1,000 seeded accounts, send transfers for 60 seconds to
 * random destinations across all accounts. 10% of transfers are immediately retried with the same
 * Idempotency-Key and payload, which must return 201 with the original transfer id.
 *
 * Run against an app started with MINT_RATE_LIMIT_ENABLED=false (see loadtest/README.md).
 */
public class TransferLoadSimulation extends Simulation {

    private static final String BASE_URL = System.getProperty("baseUrl", "http://localhost:8080");
    private static final int USERS = Integer.getInteger("users", 50);
    private static final int ACCOUNTS_PER_USER = Integer.getInteger("accountsPerUser", 20);
    private static final int DURATION_SECONDS = Integer.getInteger("durationSeconds", 60);
    private static final String OPENING_BALANCE = System.getProperty("openingBalance", "10000.00");

    private final List<Seeder.SeededUser> seeded = Seeder.seed(BASE_URL, USERS, ACCOUNTS_PER_USER, OPENING_BALANCE);
    private final List<String> allAccounts = seeded.stream().flatMap(user -> user.accountIds().stream()).toList();

    private final Iterator<Map<String, Object>> userFeeder = new Iterator<>() {
        private final AtomicInteger next = new AtomicInteger();

        @Override
        public boolean hasNext() {
            return true;
        }

        @Override
        public Map<String, Object> next() {
            Seeder.SeededUser user = seeded.get(next.getAndIncrement() % seeded.size());
            Map<String, Object> record = new HashMap<>();
            record.put("token", user.token());
            record.put("ownAccounts", user.accountIds());
            return record;
        }
    };

    private final ChainBuilder prepareTransfer = exec(session -> {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        List<String> own = session.getList("ownAccounts");
        String source = own.get(random.nextInt(own.size()));
        String destination;
        do {
            destination = allAccounts.get(random.nextInt(allAccounts.size()));
        } while (destination.equals(source));
        String amount = String.format("%d.%02d", 1 + random.nextInt(50), random.nextInt(100));
        return session
                .set("source", source)
                .set("destination", destination)
                .set("amount", amount)
                .set("idempotencyKey", UUID.randomUUID().toString())
                .set("replay", random.nextInt(100) < 10);
    });

    private final ChainBuilder transfer = exec(http("POST /transfers")
            .post("/api/v1/transfers")
            .header("Authorization", "Bearer #{token}")
            .header("Idempotency-Key", "#{idempotencyKey}")
            .body(StringBody("{\"sourceAccountId\":\"#{source}\",\"destinationAccountId\":\"#{destination}\",\"amount\":#{amount},\"currency\":\"INR\"}"))
            .check(status().is(201))
            .check(jsonPath("$.id").saveAs("transferId")));

    private final ChainBuilder replay = doIf("#{replay}").then(exec(http("POST /transfers (idempotent replay)")
            .post("/api/v1/transfers")
            .header("Authorization", "Bearer #{token}")
            .header("Idempotency-Key", "#{idempotencyKey}")
            .body(StringBody("{\"sourceAccountId\":\"#{source}\",\"destinationAccountId\":\"#{destination}\",\"amount\":#{amount},\"currency\":\"INR\"}"))
            .check(status().is(201))
            .check(jsonPath("$.id").is(session -> session.getString("transferId")))));

    private final HttpProtocolBuilder protocol = http
            .baseUrl(BASE_URL)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json")
            .shareConnections();

    private final ScenarioBuilder mixedTransfers = scenario("Mixed transfers")
            .feed(userFeeder)
            .during(Duration.ofSeconds(DURATION_SECONDS)).on(exec(prepareTransfer, transfer, replay));

    {
        setUp(mixedTransfers.injectOpen(atOnceUsers(USERS))).protocols(protocol);
    }
}
