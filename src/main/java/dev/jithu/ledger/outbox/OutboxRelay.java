package dev.jithu.ledger.outbox;

import dev.jithu.ledger.repo.OutboxRepository;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Moves committed events from the outbox table to the publisher. */
@Service
public class OutboxRelay {

    private final OutboxRepository outbox;
    private final EventPublisher publisher;
    private final int batchSize;

    public OutboxRelay(OutboxRepository outbox, EventPublisher publisher,
                       @Value("${ledger.outbox.batch-size:100}") int batchSize) {
        this.outbox = outbox;
        this.publisher = publisher;
        this.batchSize = batchSize;
    }

    /**
     * Publishes one batch and returns how many events went out. If the publisher fails part way, the
     * transaction rolls back and the whole batch is retried next time, so delivery is at least once.
     */
    @Transactional
    public int publishBatch() {
        List<OutboxEvent> events = outbox.lockUnpublished(batchSize);
        for (OutboxEvent event : events) {
            publisher.publish(event);
            outbox.markPublished(event.id());
        }
        return events.size();
    }
}
