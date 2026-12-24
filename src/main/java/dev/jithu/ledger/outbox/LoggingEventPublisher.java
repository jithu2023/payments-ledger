package dev.jithu.ledger.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Default publisher that logs events. A Kafka or SQS publisher would implement the same interface. */
@Component
public class LoggingEventPublisher implements EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(LoggingEventPublisher.class);

    @Override
    public void publish(OutboxEvent event) {
        log.info("event id={} type={} aggregate={} payload={}", event.id(), event.eventType(), event.aggregateId(),
                event.payloadJson());
    }
}
