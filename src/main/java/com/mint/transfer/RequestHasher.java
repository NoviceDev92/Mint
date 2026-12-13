package com.mint.transfer;

import com.mint.transfer.dto.TransferRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Deterministic SHA-256 fingerprint of a transfer payload, used to detect Idempotency-Key reuse
 * with a different request. Amount is normalized so 100, 100.0 and 100.0000 hash identically.
 */
public final class RequestHasher {

    private RequestHasher() {
    }

    public static String hash(TransferRequest request) {
        String canonical = request.getSourceAccountId()
                + "|" + request.getDestinationAccountId()
                + "|" + request.getAmount().stripTrailingZeros().toPlainString()
                + "|" + request.getCurrency().trim().toUpperCase(Locale.ROOT);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
