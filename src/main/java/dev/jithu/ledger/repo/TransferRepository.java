package dev.jithu.ledger.repo;

import dev.jithu.ledger.domain.Transfer;
import dev.jithu.ledger.domain.TransferCommand;
import dev.jithu.ledger.domain.TransferStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class TransferRepository {

    private final JdbcClient jdbc;

    public TransferRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Transfer> findByIdempotencyKey(String key) {
        return jdbc.sql("SELECT * FROM transfers WHERE idempotency_key = :key").param("key", key)
                .query(TransferRepository::map).optional();
    }

    public Optional<Transfer> find(UUID id) {
        return jdbc.sql("SELECT * FROM transfers WHERE id = :id").param("id", id)
                .query(TransferRepository::map).optional();
    }

    /**
     * Claims the idempotency key. Returns false if another request already holds it. If that request is still
     * in flight, Postgres makes this insert wait on the unique index until it commits or rolls back.
     */
    public boolean insertPending(UUID id, String key, TransferCommand cmd) {
        return jdbc.sql("""
                INSERT INTO transfers (id, idempotency_key, request_hash, from_account_id, to_account_id,
                                       amount_minor, currency, status)
                VALUES (:id, :key, :hash, :from, :to, :amount, :currency, 'PENDING')
                ON CONFLICT (idempotency_key) DO NOTHING
                """)
                .param("id", id).param("key", key).param("hash", cmd.requestHash())
                .param("from", cmd.fromAccountId()).param("to", cmd.toAccountId())
                .param("amount", cmd.amountMinor()).param("currency", cmd.currency())
                .update() == 1;
    }

    public void finish(UUID id, TransferStatus status, String failureReason) {
        jdbc.sql("UPDATE transfers SET status = :status, failure_reason = :reason WHERE id = :id")
                .param("status", status.name()).param("reason", failureReason).param("id", id)
                .update();
    }

    static Transfer map(ResultSet rs, int rowNum) throws SQLException {
        return new Transfer(
                rs.getObject("id", UUID.class),
                rs.getString("idempotency_key"),
                rs.getString("request_hash"),
                rs.getObject("from_account_id", UUID.class),
                rs.getObject("to_account_id", UUID.class),
                rs.getLong("amount_minor"),
                rs.getString("currency"),
                TransferStatus.valueOf(rs.getString("status")),
                rs.getString("failure_reason"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
