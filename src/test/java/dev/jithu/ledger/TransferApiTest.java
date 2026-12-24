package dev.jithu.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.outbox.enabled=false")
class TransferApiTest extends DbTest {

    @Autowired
    TestRestTemplate http;

    String alice;
    String bob;

    @BeforeEach
    void openAccounts() {
        alice = open("alice", "INR");
        bob = open("bob", "INR");
        assertThat(deposit(alice, 10_000, "dep-alice").getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void transferMovesMoneyAndWritesTwoEntries() {
        ResponseEntity<Map> res = transfer("t-1", alice, bob, 2_500, "INR");

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(res.getBody()).containsEntry("status", "COMPLETED");
        assertThat(res.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("false");
        assertThat(balance(alice)).isEqualTo(7_500);
        assertThat(balance(bob)).isEqualTo(2_500);

        List<Map> entries = http.getForObject("/transfers/" + res.getBody().get("id") + "/entries", List.class);
        assertThat(entries).hasSize(2);
        assertThat(entries).extracting(e -> ((Number) e.get("amountMinor")).longValue()).containsExactly(-2_500L, 2_500L);
    }

    @Test
    void retryWithSameKeyReplaysInsteadOfPayingTwice() {
        ResponseEntity<Map> first = transfer("t-retry", alice, bob, 1_000, "INR");
        ResponseEntity<Map> second = transfer("t-retry", alice, bob, 1_000, "INR");

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(second.getBody().get("id")).isEqualTo(first.getBody().get("id"));
        assertThat(balance(alice)).isEqualTo(9_000);
        assertThat(count("SELECT count(*) FROM ledger_entries WHERE account_id = '" + bob + "'")).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentRequestIsRejected() {
        transfer("t-reuse", alice, bob, 1_000, "INR");
        ResponseEntity<Map> res = transfer("t-reuse", alice, bob, 9_999, "INR");

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody()).containsEntry("code", "idempotency-key-reused");
        assertThat(balance(alice)).isEqualTo(9_000);
    }

    @Test
    void insufficientFundsIsRejectedStoredAndReplayedConsistently() {
        ResponseEntity<Map> res = transfer("t-big", alice, bob, 10_001, "INR");
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody()).containsEntry("status", "REJECTED").containsEntry("failureReason", "INSUFFICIENT_FUNDS");
        assertThat(balance(alice)).isEqualTo(10_000);

        // The retry gets the same stored answer, even though nothing about the accounts changed.
        ResponseEntity<Map> retry = transfer("t-big", alice, bob, 10_001, "INR");
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(retry.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(retry.getBody().get("id")).isEqualTo(res.getBody().get("id"));
    }

    @Test
    void exactBalanceCanBeSpentToZero() {
        assertThat(transfer("t-all", alice, bob, 10_000, "INR").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(balance(alice)).isZero();
    }

    @Test
    void invalidRequestsAreRejectedWithClearCodes() {
        assertThat(transfer("t-same", alice, alice, 1, "INR").getBody()).containsEntry("code", "same-account");
        assertThat(transfer("t-neg", alice, bob, -5, "INR").getBody()).containsEntry("code", "invalid-request");
        assertThat(transfer("t-zero", alice, bob, 0, "INR").getBody()).containsEntry("code", "invalid-request");
        assertThat(transfer(null, alice, bob, 1, "INR").getBody()).containsEntry("code", "idempotency-key-required");

        ResponseEntity<Map> unknown = transfer("t-unknown", alice, UUID.randomUUID().toString(), 1, "INR");
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        String usd = open("carol", "USD");
        ResponseEntity<Map> mismatch = transfer("t-usd", alice, usd, 1, "INR");
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(mismatch.getBody()).containsEntry("code", "currency-mismatch");

        // None of the rejected requests touched any balance or wrote any entry.
        assertThat(balance(alice)).isEqualTo(10_000);
        assertThat(count("SELECT count(*) FROM transfers")).isEqualTo(1); // only the deposit
    }

    @Test
    void statementIsNewestFirstAndPaginates() {
        for (int i = 0; i < 5; i++) {
            transfer("t-page-" + i, alice, bob, 100, "INR");
        }
        Map page1 = http.getForObject("/accounts/" + alice + "/entries?limit=4", Map.class);
        List<Map> e1 = (List<Map>) page1.get("entries");
        assertThat(e1).hasSize(4);
        assertThat(((Number) e1.get(0).get("balanceAfter")).longValue()).isEqualTo(9_500);

        Map page2 = http.getForObject("/accounts/" + alice + "/entries?limit=4&beforeId=" + page1.get("nextBeforeId"),
                Map.class);
        List<Map> e2 = (List<Map>) page2.get("entries");
        assertThat(e2).hasSize(2); // the 5th transfer and the deposit
        assertThat(((Number) e2.get(1).get("amountMinor")).longValue()).isEqualTo(10_000);
    }

    @Test
    void reconciliationPassesAfterActivity() {
        transfer("t-r1", alice, bob, 4_000, "INR");
        transfer("t-r2", bob, alice, 1_000, "INR");
        ResponseEntity<Map> res = http.getForEntity("/admin/reconciliation", Map.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).containsEntry("ok", true);
    }

    @Test
    void reconciliationCatchesABalanceChangedOutsideTheLedger() {
        jdbc.sql("UPDATE accounts SET balance_minor = balance_minor + 1 WHERE id = CAST(:id AS uuid)")
                .param("id", alice).update();
        ResponseEntity<Map> res = http.getForEntity("/admin/reconciliation", Map.class);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat((List<String>) res.getBody().get("balanceMismatches")).containsExactly(alice);
    }

    // ------------------------------------------------------------------ helpers

    String open(String owner, String currency) {
        Map body = http.postForObject("/accounts", Map.of("owner", owner, "currency", currency), Map.class);
        return (String) body.get("id");
    }

    ResponseEntity<Map> deposit(String account, long amount, String key) {
        return post("/accounts/" + account + "/deposits", key, Map.of("amountMinor", amount));
    }

    ResponseEntity<Map> transfer(String key, String from, String to, long amount, String currency) {
        return post("/transfers", key,
                Map.of("fromAccountId", from, "toAccountId", to, "amountMinor", amount, "currency", currency));
    }

    ResponseEntity<Map> post(String path, String key, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return http.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
    }

    long balance(String account) {
        return ((Number) http.getForObject("/accounts/" + account, Map.class).get("balanceMinor")).longValue();
    }
}
