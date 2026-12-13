package com.mint.integration;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full HTTP stack (security filter, rate limiter, validation, service, PostgreSQL). Each test
 * uses a fresh user so the 10 transfers/minute rate limit never interferes.
 */
class TransferValidationIT extends AbstractIntegrationTest {

    private static final String NUMERIC_19_4_MAX = "999999999999999.9999";

    @Test
    void negativeAmountIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, destination, "-5.00", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertUnchanged(source, "100", destination, "0");
    }

    @Test
    void zeroAmountIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, destination, "0", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertUnchanged(source, "100", destination, "0");
    }

    @Test
    void sameAccountTransferIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, source, "10", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(response).get("code").asText()).isEqualTo("SELF_TRANSFER_NOT_ALLOWED");
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void unknownAccountIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, UUID.randomUUID(), "10", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void insufficientFundsIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, destination, "100.0001", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(json(response).get("code").asText()).isEqualTo("INSUFFICIENT_FUNDS");
        assertUnchanged(source, "100", destination, "0");
    }

    @Test
    void exactBalanceTransferDrainsAccountToZero() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100.0001");
        UUID destination = createAccount(user, "0");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, destination, "100.0001", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertUnchanged(source, "0", destination, "100.0001");
    }

    @Test
    void amountWithMoreThanFourDecimalPlacesIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, destination, "1.00005", "INR");

        System.out.printf("Scale probe: status=%s source=%s destination=%s%n",
                response.getStatusCode(), balanceOf(source), balanceOf(destination));
        assertThat(balanceOf(source).add(balanceOf(destination))).as("money conserved").isEqualByComparingTo("100");
        assertUnchanged(source, "100", destination, "0");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void numericMaxTransferSucceedsAndOverflowIsRejectedWithoutMovingMoney() {
        TestUser user = registerUser();
        UUID whale = createAccount(user, NUMERIC_19_4_MAX);
        UUID vault = createAccount(user, "0");
        UUID dust = createAccount(user, "0.0001");

        ResponseEntity<String> maxTransfer = postTransfer(user, UUID.randomUUID(), whale, vault, NUMERIC_19_4_MAX, "INR");
        ResponseEntity<String> overflow = postTransfer(user, UUID.randomUUID(), dust, vault, "0.0001", "INR");

        assertThat(maxTransfer.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(json(maxTransfer).get("amount").decimalValue()).isEqualByComparingTo(NUMERIC_19_4_MAX);
        assertThat(overflow.getStatusCode().is4xxClientError()).as("overflow status %s", overflow.getStatusCode()).isTrue();
        assertThat(balanceOf(whale)).isEqualByComparingTo("0");
        assertThat(balanceOf(vault)).isEqualByComparingTo(NUMERIC_19_4_MAX);
        assertThat(balanceOf(dust)).isEqualByComparingTo("0.0001");
        LedgerAssertions.assertGlobalInvariants(jdbc);
    }

    @Test
    void amountAboveNumericMaxIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");

        ResponseEntity<String> response = postTransfer(user, UUID.randomUUID(), source, destination, "1000000000000000", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertUnchanged(source, "100", destination, "0");
    }

    @Test
    void missingIdempotencyKeyIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");

        ResponseEntity<String> response = postTransfer(user, null, source, destination, "10", "INR");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertUnchanged(source, "100", destination, "0");
    }

    @Test
    void malformedIdempotencyKeyIsRejected() {
        TestUser user = registerUser();
        UUID source = createAccount(user, "100");
        UUID destination = createAccount(user, "0");
        HttpHeaders headers = authHeaders(user);
        headers.set("Idempotency-Key", "not-a-uuid");
        Map<String, Object> body = Map.of("sourceAccountId", source, "destinationAccountId", destination, "amount", 10, "currency", "INR");

        ResponseEntity<String> response = rest.exchange("/api/v1/transfers", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertUnchanged(source, "100", destination, "0");
    }

    private void assertUnchanged(UUID source, String sourceBalance, UUID destination, String destinationBalance) {
        assertThat(balanceOf(source)).isEqualByComparingTo(sourceBalance);
        assertThat(balanceOf(destination)).isEqualByComparingTo(destinationBalance);
    }
}
