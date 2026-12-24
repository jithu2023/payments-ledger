package dev.jithu.ledger.service;

import dev.jithu.ledger.domain.Account;
import dev.jithu.ledger.domain.LedgerEntry;
import dev.jithu.ledger.domain.LedgerException;
import dev.jithu.ledger.repo.AccountRepository;
import dev.jithu.ledger.repo.LedgerEntryRepository;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
public class AccountService {

    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");

    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;

    public AccountService(AccountRepository accounts, LedgerEntryRepository entries) {
        this.accounts = accounts;
        this.entries = entries;
    }

    public Account open(String owner, String currency) {
        requireCurrency(currency);
        UUID id = UUID.randomUUID();
        accounts.insert(id, owner, currency, false);
        return get(id);
    }

    public Account get(UUID id) {
        return accounts.find(id).orElseThrow(() -> LedgerException.notFound("account " + id));
    }

    public List<LedgerEntry> statement(UUID accountId, Long beforeId, int limit) {
        get(accountId);
        return entries.page(accountId, beforeId, Math.min(Math.max(limit, 1), 200));
    }

    /**
     * The account that represents money entering or leaving the system in one currency (a bank settlement
     * account in real life). It is the only kind of account allowed to go negative, which keeps deposits
     * double-entry: a deposit is a transfer from this account to a customer.
     */
    public UUID systemAccount(String currency) {
        requireCurrency(currency);
        UUID id = UUID.nameUUIDFromBytes(("system:external:" + currency).getBytes(StandardCharsets.UTF_8));
        accounts.insert(id, "external:" + currency, currency, true);
        return id;
    }

    static void requireCurrency(String currency) {
        if (currency == null || !CURRENCY.matcher(currency).matches()) {
            throw LedgerException.badRequest("invalid-currency", "currency must be a 3-letter ISO code like INR");
        }
    }
}
