package dev.jithu.ledger.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ledger.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPoller {

    private static final Logger log = LoggerFactory.getLogger(OutboxPoller.class);
    private final OutboxRelay relay;

    public OutboxPoller(OutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${ledger.outbox.poll-interval-ms:500}")
    public void poll() {
        try {
            while (relay.publishBatch() > 0) {
                // keep draining while there is a backlog
            }
        } catch (RuntimeException e) {
            log.warn("outbox publish failed, will retry: {}", e.getMessage());
        }
    }
}
