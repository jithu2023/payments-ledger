package dev.jithu.ledger.repo;

import dev.jithu.ledger.domain.LedgerEntry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LedgerEntryRepository {

    private final JdbcClient jdbc;

    public LedgerEntryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID transferId, UUID accountId, long amountMinor, long balanceAfter) {
        jdbc.sql("""
                INSERT INTO ledger_entries (transfer_id, account_id, amount_minor, balance_after)
                VALUES (:transferId, :accountId, :amount, :balanceAfter)
                """)
                .param("transferId", transferId).param("accountId", accountId)
                .param("amount", amountMinor).param("balanceAfter", balanceAfter)
                .update();
    }

    /** Newest first, keyset-paginated by entry id so deep pages stay fast. */
    public List<LedgerEntry> page(UUID accountId, Long beforeId, int limit) {
        long before = beforeId == null ? Long.MAX_VALUE : beforeId;
        return jdbc.sql("""
                SELECT * FROM ledger_entries
                WHERE account_id = :accountId AND id < :beforeId
                ORDER BY id DESC
                LIMIT :limit
                """)
                .param("accountId", accountId).param("beforeId", before).param("limit", limit)
                .query(LedgerEntryRepository::map)
                .list();
    }

    public List<LedgerEntry> forTransfer(UUID transferId) {
        return jdbc.sql("SELECT * FROM ledger_entries WHERE transfer_id = :id ORDER BY id")
                .param("id", transferId)
                .query(LedgerEntryRepository::map)
                .list();
    }

    static LedgerEntry map(ResultSet rs, int rowNum) throws SQLException {
        return new LedgerEntry(
                rs.getLong("id"),
                rs.getObject("transfer_id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getLong("amount_minor"),
                rs.getLong("balance_after"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
