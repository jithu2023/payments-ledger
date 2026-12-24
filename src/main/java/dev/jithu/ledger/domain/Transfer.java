package dev.jithu.ledger.domain;

import java.time.Instant;
import java.util.UUID;

public record Transfer(UUID id, String idempotencyKey, String requestHash, UUID fromAccountId, UUID toAccountId,
                       long amountMinor, String currency, TransferStatus status, String failureReason,
                       Instant createdAt) {
}
