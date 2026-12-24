package dev.jithu.ledger.domain;

import java.time.Instant;
import java.util.UUID;

/** A ledger account. Balances are whole minor units (paise for INR), never floating point. */
public record Account(UUID id, String owner, String currency, boolean allowNegative, long balanceMinor,
                      Instant createdAt) {
}
