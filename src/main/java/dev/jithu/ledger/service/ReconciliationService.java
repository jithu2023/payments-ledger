package dev.jithu.ledger.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checks the ledger's invariants from the raw tables:
 * every stored balance equals the sum of its entries, every completed transfer has exactly two entries that
 * sum to zero, and all balances in a currency sum to zero (the system account holds the other side).
 */
@Service
public class ReconciliationService {

    private final JdbcClient jdbc;

    public ReconciliationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Report(boolean ok, long accountsChecked, long transfersChecked, List<UUID> balanceMismatches,
                         List<UUID> unbalancedTransfers, Map<String, Long> totalsByCurrency) {
    }

    /** Repeatable read gives one consistent snapshot even while transfers keep running. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report run() {
        long accounts = jdbc.sql("SELECT count(*) FROM accounts").query((rs, n) -> rs.getLong(1)).single();
        long transfers = jdbc.sql("SELECT count(*) FROM transfers WHERE status = 'COMPLETED'")
                .query((rs, n) -> rs.getLong(1)).single();

        List<UUID> mismatches = jdbc.sql("""
                SELECT a.id FROM accounts a
                LEFT JOIN (SELECT account_id, sum(amount_minor) AS total FROM ledger_entries GROUP BY account_id) e
                       ON e.account_id = a.id
                WHERE a.balance_minor <> coalesce(e.total, 0)
                """).query((rs, n) -> rs.getObject(1, UUID.class)).list();

        List<UUID> unbalanced = jdbc.sql("""
                SELECT t.id FROM transfers t
                LEFT JOIN ledger_entries e ON e.transfer_id = t.id
                WHERE t.status = 'COMPLETED'
                GROUP BY t.id
                HAVING count(e.id) <> 2 OR coalesce(sum(e.amount_minor), 0) <> 0
                UNION
                SELECT DISTINCT e.transfer_id FROM ledger_entries e
                JOIN transfers t ON t.id = e.transfer_id
                WHERE t.status <> 'COMPLETED'
                """).query((rs, n) -> rs.getObject(1, UUID.class)).list();

        Map<String, Long> totals = jdbc.sql("SELECT currency, sum(balance_minor) FROM accounts GROUP BY currency")
                .query((rs, n) -> Map.entry(rs.getString(1).trim(), rs.getLong(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        boolean ok = mismatches.isEmpty() && unbalanced.isEmpty() && totals.values().stream().allMatch(v -> v == 0);
        return new Report(ok, accounts, transfers, mismatches, unbalanced, totals);
    }
}
