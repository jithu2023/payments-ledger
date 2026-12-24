package dev.jithu.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.jithu.ledger.domain.TransferCommand;
import dev.jithu.ledger.domain.TransferStatus;
import dev.jithu.ledger.service.AccountService;
import dev.jithu.ledger.service.ReconciliationService;
import dev.jithu.ledger.service.TransferResult;
import dev.jithu.ledger.service.TransferService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Hammers the transfer path from many threads and checks the invariants that matter for money:
 * nothing created or destroyed, no overdrafts, no deadlocks, retries never pay twice.
 */
@SpringBootTest(properties = {"ledger.outbox.enabled=false", "spring.datasource.hikari.maximum-pool-size=32"})
class ConcurrencyTest extends DbTest {

    @Autowired
    AccountService accounts;
    @Autowired
    TransferService transfers;
    @Autowired
    ReconciliationService reconciliation;

    @Test
    void randomTransfersConserveMoneyAndNeverOverdraw() throws Exception {
        List<UUID> ids = fundedAccounts(20, 100_000);
        long totalBefore = sumOf(ids);
        ConcurrentLinkedQueue<TransferResult> results = new ConcurrentLinkedQueue<>();

        List<Throwable> errors = runConcurrently(32, 150, (thread, i) -> {
            ThreadLocalRandom r = ThreadLocalRandom.current();
            UUID from = ids.get(r.nextInt(ids.size()));
            UUID to;
            do {
                to = ids.get(r.nextInt(ids.size()));
            } while (to.equals(from));
            results.add(transfers.transfer(UUID.randomUUID().toString(),
                    new TransferCommand(from, to, r.nextLong(1, 20_001), "INR")));
        });

        assertThat(errors).isEmpty();
        assertThat(results).hasSize(32 * 150);
        assertThat(sumOf(ids)).isEqualTo(totalBefore);
        assertThat(count("SELECT min(balance_minor) FROM accounts WHERE NOT allow_negative")).isGreaterThanOrEqualTo(0);
        long completed = results.stream().filter(t -> t.transfer().status() == TransferStatus.COMPLETED).count();
        assertThat(count("SELECT count(*) FROM ledger_entries")).isEqualTo(2 * (completed + ids.size()));
        assertThat(reconciliation.run().ok()).isTrue();
    }

    @Test
    void hotAccountCannotBeOverspentByParallelRequests() throws Exception {
        List<UUID> ids = fundedAccounts(2, 10_000);
        ConcurrentLinkedQueue<TransferResult> results = new ConcurrentLinkedQueue<>();

        List<Throwable> errors = runConcurrently(50, 1, (thread, i) -> results.add(transfers.transfer("hot-" + thread,
                new TransferCommand(ids.get(0), ids.get(1), 1_000, "INR"))));

        assertThat(errors).isEmpty();
        assertThat(results.stream().filter(t -> t.transfer().status() == TransferStatus.COMPLETED)).hasSize(10);
        assertThat(results.stream().filter(t -> t.transfer().status() == TransferStatus.REJECTED)).hasSize(40);
        assertThat(accounts.get(ids.get(0)).balanceMinor()).isZero();
        assertThat(accounts.get(ids.get(1)).balanceMinor()).isEqualTo(20_000);
    }

    @Test
    void oppositeDirectionTransfersDoNotDeadlock() throws Exception {
        List<UUID> ids = fundedAccounts(2, 1_000_000);

        List<Throwable> errors = runConcurrently(16, 100, (thread, i) -> {
            UUID from = thread % 2 == 0 ? ids.get(0) : ids.get(1);
            UUID to = thread % 2 == 0 ? ids.get(1) : ids.get(0);
            transfers.transfer(UUID.randomUUID().toString(), new TransferCommand(from, to, 7, "INR"));
        });

        assertThat(errors).isEmpty();
        assertThat(sumOf(ids)).isEqualTo(2_000_000);
        assertThat(reconciliation.run().ok()).isTrue();
    }

    @Test
    void simultaneousRetriesWithOneKeyCreateExactlyOneTransfer() throws Exception {
        List<UUID> ids = fundedAccounts(2, 100_000);
        ConcurrentLinkedQueue<TransferResult> results = new ConcurrentLinkedQueue<>();

        List<Throwable> errors = runConcurrently(40, 1, (thread, i) -> results.add(transfers.transfer("one-key",
                new TransferCommand(ids.get(0), ids.get(1), 500, "INR"))));

        assertThat(errors).isEmpty();
        assertThat(results.stream().map(t -> t.transfer().id()).distinct()).hasSize(1);
        assertThat(results.stream().filter(t -> !t.replayed())).hasSize(1);
        assertThat(count("SELECT count(*) FROM transfers WHERE idempotency_key = 'one-key'")).isEqualTo(1);
        assertThat(accounts.get(ids.get(0)).balanceMinor()).isEqualTo(99_500);
    }

    // ------------------------------------------------------------------ helpers

    interface Work {
        void run(int thread, int iteration) throws Exception;
    }

    /** Starts all threads at once (a latch) to maximise contention, and collects every failure. */
    List<Throwable> runConcurrently(int threads, int iterations, Work work) throws InterruptedException {
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int t = 0; t < threads; t++) {
                int thread = t;
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < iterations; i++) {
                            work.run(thread, i);
                        }
                    } catch (Throwable e) {
                        errors.add(e);
                    }
                });
            }
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(3, TimeUnit.MINUTES)).isTrue();
        }
        return errors;
    }

    List<UUID> fundedAccounts(int n, long each) {
        UUID system = accounts.systemAccount("INR");
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            UUID id = accounts.open("user-" + i, "INR").id();
            transfers.transfer("fund-" + id, new TransferCommand(system, id, each, "INR"));
            ids.add(id);
        }
        return ids;
    }

    long sumOf(List<UUID> ids) {
        return ids.stream().mapToLong(id -> accounts.get(id).balanceMinor()).sum();
    }
}
