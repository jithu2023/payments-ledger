package dev.jithu.ledger.repo;

import dev.jithu.ledger.domain.Account;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, String owner, String currency, boolean allowNegative) {
        jdbc.sql("""
                INSERT INTO accounts (id, owner, currency, allow_negative)
                VALUES (:id, :owner, :currency, :allowNegative)
                ON CONFLICT (id) DO NOTHING
                """)
                .param("id", id).param("owner", owner).param("currency", currency)
                .param("allowNegative", allowNegative)
                .update();
    }

    public Optional<Account> find(UUID id) {
        return jdbc.sql("SELECT * FROM accounts WHERE id = :id").param("id", id).query(AccountRepository::map)
                .optional();
    }

    /**
     * Locks both accounts of a transfer. Rows are always locked in id order, so two transfers between the same
     * pair in opposite directions wait for each other instead of deadlocking.
     */
    public List<Account> lockInIdOrder(UUID first, UUID second) {
        return jdbc.sql("SELECT * FROM accounts WHERE id IN (:a, :b) ORDER BY id FOR UPDATE")
                .param("a", first).param("b", second)
                .query(AccountRepository::map).list();
    }

    /** Applies a signed change and returns the new balance. */
    public long addToBalance(UUID id, long deltaMinor) {
        return jdbc.sql("UPDATE accounts SET balance_minor = balance_minor + :delta WHERE id = :id RETURNING balance_minor")
                .param("delta", deltaMinor).param("id", id)
                .query((rs, n) -> rs.getLong(1)).single();
    }

    static Account map(ResultSet rs, int rowNum) throws SQLException {
        return new Account(
                rs.getObject("id", UUID.class),
                rs.getString("owner"),
                rs.getString("currency"),
                rs.getBoolean("allow_negative"),
                rs.getLong("balance_minor"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
