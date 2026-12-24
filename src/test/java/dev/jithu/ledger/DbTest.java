package dev.jithu.ledger;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Tests run against a real Postgres (DB_URL); every test starts from empty tables. */
public abstract class DbTest {

    @Autowired
    protected JdbcClient jdbc;

    @BeforeEach
    void cleanDatabase() {
        jdbc.sql("TRUNCATE outbox_events, ledger_entries, transfers, accounts CASCADE").update();
    }

    protected long count(String sql) {
        return jdbc.sql(sql).query((rs, n) -> rs.getLong(1)).single();
    }
}
