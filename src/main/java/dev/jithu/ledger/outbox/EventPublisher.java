package dev.jithu.ledger.outbox;

/** Where outbox events go: a message broker in production. Throwing leaves the event to be retried. */
public interface EventPublisher {

    void publish(OutboxEvent event);
}
