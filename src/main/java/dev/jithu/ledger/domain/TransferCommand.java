package dev.jithu.ledger.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** What the caller asked for. Its hash is stored with the idempotency key to detect key reuse. */
public record TransferCommand(UUID fromAccountId, UUID toAccountId, long amountMinor, String currency) {

    public String requestHash() {
        String canonical = fromAccountId + "|" + toAccountId + "|" + amountMinor + "|" + currency;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available in the JDK", e);
        }
    }
}
