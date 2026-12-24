package dev.jithu.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.jithu.ledger.domain.TransferCommand;
import dev.jithu.ledger.outbox.EventPublisher;
import dev.jithu.ledger.outbox.OutboxEvent;
import dev.jithu.ledger.outbox.OutboxRelay;
import dev.jithu.ledger.repo.OutboxRepository;
import dev.jithu.ledger.service.AccountService;
import dev.jithu.ledger.service.TransferService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@SpringBootTest(properties = "ledger.outbox.enabled=false")
class OutboxTest extends DbTest {

    /** Records published events, and can be told to fail to simulate a broker outage. */
    static class RecordingPublisher implements EventPublisher {
        final List<OutboxEvent> published = new CopyOnWriteArrayList<>();
        volatile boolean failing;

        @Override
        public void publish(OutboxEvent event) {
            if (failing) {
                throw new IllegalStateException("broker unavailable");
            }
            published.add(event);
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        RecordingPublisher recordingPublisher() {
            return new RecordingPublisher();
        }
    }

    @Autowired
    RecordingPublisher publisher;
    @Autowired
    OutboxRelay relay;
    @Autowired
    OutboxRepository outbox;
    @Autowired
    AccountService accounts;
    @Autowired
    TransferService transfers;

    UUID alice;
    UUID bob;

    @BeforeEach
    void setUp() {
        publisher.published.clear();
        publisher.failing = false;
        UUID system = accounts.systemAccount("INR");
        alice = accounts.open("alice", "INR").id();
        bob = accounts.open("bob", "INR").id();
        transfers.transfer("fund", new TransferCommand(system, alice, 1_000, "INR"));
    }

    @Test
    void everyTransferWritesAnEventInTheSameTransaction() {
        transfers.transfer("ok", new TransferCommand(alice, bob, 400, "INR"));
        transfers.transfer("too-big", new TransferCommand(alice, bob, 5_000, "INR"));

        assertThat(count("SELECT count(*) FROM outbox_events WHERE event_type = 'TransferCompleted'")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE event_type = 'TransferRejected'")).isEqualTo(1);
    }

    @Test
    void aFailedTransferLeavesNoEventBehind() {
        assertThatThrownBy(() -> transfers.transfer("bad", new TransferCommand(alice, UUID.randomUUID(), 1, "INR")))
                .hasMessageContaining("not found");
        assertThat(count("SELECT count(*) FROM outbox_events")).isEqualTo(1); // only the funding transfer
    }

    @Test
    void relayPublishesInOrderAndMarksEventsDone() {
        transfers.transfer("ok", new TransferCommand(alice, bob, 400, "INR"));

        assertThat(relay.publishBatch()).isEqualTo(2);
        assertThat(publisher.published).extracting(OutboxEvent::id).isSorted();
        assertThat(outbox.countUnpublished()).isZero();
        assertThat(relay.publishBatch()).isZero();
    }

    @Test
    void brokerOutageKeepsEventsForTheNextAttempt() {
        publisher.failing = true;
        assertThatThrownBy(relay::publishBatch).hasMessageContaining("broker unavailable");
        assertThat(outbox.countUnpublished()).isEqualTo(1);

        publisher.failing = false;
        assertThat(relay.publishBatch()).isEqualTo(1);
        assertThat(outbox.countUnpublished()).isZero();
    }
}
