package dev.jithu.ledger.outbox;

import java.time.Instant;
import java.util.UUID;

/** An event waiting in the outbox. Consumers should de-duplicate on {@code id}: delivery is at least once. */
public record OutboxEvent(long id, UUID aggregateId, String eventType, String payloadJson, Instant createdAt) {
}
