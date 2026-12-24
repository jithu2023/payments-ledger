package dev.jithu.ledger.service;

import dev.jithu.ledger.domain.Transfer;

/** The transfer plus whether this response replays an earlier request with the same idempotency key. */
public record TransferResult(Transfer transfer, boolean replayed) {
}
