package dev.jithu.ledger.repo;

import dev.jithu.ledger.outbox.OutboxEvent;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OutboxRepository {

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID aggregateId, String eventType, String payloadJson) {
        jdbc.sql("""
                INSERT INTO outbox_events (aggregate_id, event_type, payload)
                VALUES (:aggregateId, :type, CAST(:payload AS jsonb))
                """)
                .param("aggregateId", aggregateId).param("type", eventType).param("payload", payloadJson)
                .update();
    }

    /**
     * Claims a batch of unpublished events. SKIP LOCKED lets several app instances relay in parallel without
     * picking the same rows.
     */
    public List<OutboxEvent> lockUnpublished(int limit) {
        return jdbc.sql("""
                SELECT id, aggregate_id, event_type, payload::text AS payload, created_at
                FROM outbox_events
                WHERE published_at IS NULL
                ORDER BY id
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
                """)
                .param("limit", limit)
                .query((rs, n) -> new OutboxEvent(
                        rs.getLong("id"),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("event_type"),
                        rs.getString("payload"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    public void markPublished(long id) {
        jdbc.sql("UPDATE outbox_events SET published_at = now() WHERE id = :id").param("id", id).update();
    }

    public long countUnpublished() {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
                .query((rs, n) -> rs.getLong(1)).single();
    }
}
