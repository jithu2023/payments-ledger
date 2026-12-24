package dev.jithu.ledger.domain;

import java.time.Instant;
import java.util.UUID;

/** One side of a transfer. Debits are negative, credits positive; a transfer's entries sum to zero. */
public record LedgerEntry(long id, UUID transferId, UUID accountId, long amountMinor, long balanceAfter,
                          Instant createdAt) {
}
