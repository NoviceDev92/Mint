package com.mint.load;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Creates load-test users and accounts through the public API before the simulation starts.
 */
final class Seeder {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private Seeder() {
    }

    static List<SeededUser> seed(String baseUrl, int users, int accountsPerUser, String openingBalance) {
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<SeededUser>> futures = new ArrayList<>();
            for (int i = 0; i < users; i++) {
                futures.add(pool.submit(() -> seedUser(baseUrl, accountsPerUser, openingBalance)));
            }
            List<SeededUser> seeded = new ArrayList<>();
            for (Future<SeededUser> future : futures) {
                seeded.add(future.get());
            }
            System.out.printf("Seeded %d users and %d accounts with opening balance %s each%n",
                    seeded.size(), seeded.stream().mapToInt(user -> user.accountIds().size()).sum(), openingBalance);
            return seeded;
        } catch (Exception e) {
            throw new IllegalStateException("Seeding failed", e);
        }
    }

    private static SeededUser seedUser(String baseUrl, int accountsPerUser, String openingBalance) throws Exception {
        String email = "load-" + UUID.randomUUID() + "@mint.test";
        JsonNode auth = post(baseUrl + "/api/v1/auth/register", null,
                "{\"email\":\"" + email + "\",\"password\":\"load-correct-horse-battery\",\"fullName\":\"Load User\"}");
        String token = auth.get("accessToken").asText();
        List<String> accounts = new ArrayList<>();
        for (int i = 0; i < accountsPerUser; i++) {
            JsonNode account = post(baseUrl + "/api/v1/accounts", token,
                    "{\"currency\":\"INR\",\"initialDeposit\":" + openingBalance + "}");
            accounts.add(account.get("id").asText());
        }
        return new SeededUser(token, List.copyOf(accounts));
    }

    private static JsonNode post(String url, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<String> response = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new IllegalStateException(url + " returned " + response.statusCode() + ": " + response.body());
        }
        return MAPPER.readTree(response.body());
    }

    record SeededUser(String token, List<String> accountIds) {
    }
}
