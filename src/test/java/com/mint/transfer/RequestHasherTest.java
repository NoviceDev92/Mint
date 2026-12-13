package com.mint.transfer;

import com.mint.transfer.dto.TransferRequest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RequestHasherTest {

    private final UUID source = UUID.randomUUID();
    private final UUID destination = UUID.randomUUID();

    @Test
    void equivalentPayloadsProduceSameHash() {
        String a = RequestHasher.hash(new TransferRequest(source, destination, new BigDecimal("100"), "inr"));
        String b = RequestHasher.hash(new TransferRequest(source, destination, new BigDecimal("100.0000"), " INR "));

        assertThat(a).isEqualTo(b).hasSize(64);
    }

    @Test
    void anyFieldChangeProducesDifferentHash() {
        String base = RequestHasher.hash(new TransferRequest(source, destination, new BigDecimal("100"), "INR"));

        assertThat(RequestHasher.hash(new TransferRequest(destination, source, new BigDecimal("100"), "INR"))).isNotEqualTo(base);
        assertThat(RequestHasher.hash(new TransferRequest(source, destination, new BigDecimal("100.0001"), "INR"))).isNotEqualTo(base);
        assertThat(RequestHasher.hash(new TransferRequest(source, destination, new BigDecimal("100"), "USD"))).isNotEqualTo(base);
    }
}
