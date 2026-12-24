package dev.jithu.ledger.service;

import dev.jithu.ledger.domain.Account;
import dev.jithu.ledger.domain.LedgerEntry;
import dev.jithu.ledger.domain.LedgerException;
import dev.jithu.ledger.domain.Transfer;
import dev.jithu.ledger.domain.TransferCommand;
import dev.jithu.ledger.domain.TransferStatus;
import dev.jithu.ledger.repo.AccountRepository;
import dev.jithu.ledger.repo.LedgerEntryRepository;
import dev.jithu.ledger.repo.OutboxRepository;
import dev.jithu.ledger.repo.TransferRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves money between two accounts in one database transaction.
 *
 * <ol>
 *   <li>If the idempotency key was seen before, return the stored result (or reject a different request).</li>
 *   <li>Lock both accounts in id order, so opposite-direction transfers cannot deadlock.</li>
 *   <li>Claim the idempotency key with an insert that waits on the unique index if a twin request is in flight.</li>
 *   <li>Check currency and funds, then write the balance changes, two ledger entries and an outbox event.</li>
 * </ol>
 */
@Service
public class TransferService {

    public static final String INSUFFICIENT_FUNDS = "INSUFFICIENT_FUNDS";

    private final AccountRepository accounts;
    private final TransferRepository transfers;
    private final LedgerEntryRepository entries;
    private final OutboxRepository outbox;

    public TransferService(AccountRepository accounts, TransferRepository transfers, LedgerEntryRepository entries,
                           OutboxRepository outbox) {
        this.accounts = accounts;
        this.transfers = transfers;
        this.entries = entries;
        this.outbox = outbox;
    }

    @Transactional
    public TransferResult transfer(String idempotencyKey, TransferCommand cmd) {
        validate(idempotencyKey, cmd);

        var earlier = transfers.findByIdempotencyKey(idempotencyKey);
        if (earlier.isPresent()) {
            return replay(earlier.get(), cmd);
        }

        Map<UUID, Account> locked = accounts.lockInIdOrder(cmd.fromAccountId(), cmd.toAccountId()).stream()
                .collect(Collectors.toMap(Account::id, Function.identity()));
        Account from = locked.get(cmd.fromAccountId());
        Account to = locked.get(cmd.toAccountId());
        if (from == null) {
            throw LedgerException.notFound("account " + cmd.fromAccountId());
        }
        if (to == null) {
            throw LedgerException.notFound("account " + cmd.toAccountId());
        }
        if (!from.currency().equals(cmd.currency()) || !to.currency().equals(cmd.currency())) {
            throw LedgerException.unprocessable("currency-mismatch",
                    "both accounts must hold " + cmd.currency() + " (from: " + from.currency() + ", to: "
                            + to.currency() + ")");
        }

        UUID transferId = UUID.randomUUID();
        if (!transfers.insertPending(transferId, idempotencyKey, cmd)) {
            // A twin request with the same key committed while we waited for the account locks.
            return replay(transfers.findByIdempotencyKey(idempotencyKey).orElseThrow(), cmd);
        }

        if (!from.allowNegative() && from.balanceMinor() < cmd.amountMinor()) {
            transfers.finish(transferId, TransferStatus.REJECTED, INSUFFICIENT_FUNDS);
            outbox.insert(transferId, "TransferRejected", eventJson(transferId, cmd, INSUFFICIENT_FUNDS));
            return new TransferResult(transfers.find(transferId).orElseThrow(), false);
        }

        long fromBalance = accounts.addToBalance(from.id(), -cmd.amountMinor());
        long toBalance = accounts.addToBalance(to.id(), cmd.amountMinor());
        entries.insert(transferId, from.id(), -cmd.amountMinor(), fromBalance);
        entries.insert(transferId, to.id(), cmd.amountMinor(), toBalance);
        transfers.finish(transferId, TransferStatus.COMPLETED, null);
        outbox.insert(transferId, "TransferCompleted", eventJson(transferId, cmd, null));
        return new TransferResult(transfers.find(transferId).orElseThrow(), false);
    }

    public Transfer get(UUID id) {
        return transfers.find(id).orElseThrow(() -> LedgerException.notFound("transfer " + id));
    }

    public List<LedgerEntry> entriesOf(UUID transferId) {
        return entries.forTransfer(transferId);
    }

    private static TransferResult replay(Transfer earlier, TransferCommand cmd) {
        if (!earlier.requestHash().equals(cmd.requestHash())) {
            throw LedgerException.unprocessable("idempotency-key-reused",
                    "this Idempotency-Key was already used for a different request");
        }
        return new TransferResult(earlier, true);
    }

    private static void validate(String key, TransferCommand cmd) {
        if (key == null || key.isBlank() || key.length() > 255) {
            throw LedgerException.badRequest("idempotency-key-required",
                    "send an Idempotency-Key header of 1 to 255 characters");
        }
        if (cmd.fromAccountId() == null || cmd.toAccountId() == null) {
            throw LedgerException.badRequest("account-required", "fromAccountId and toAccountId are required");
        }
        if (cmd.fromAccountId().equals(cmd.toAccountId())) {
            throw LedgerException.badRequest("same-account", "cannot transfer to the same account");
        }
        if (cmd.amountMinor() <= 0) {
            throw LedgerException.badRequest("invalid-amount", "amountMinor must be a positive whole number");
        }
        AccountService.requireCurrency(cmd.currency());
    }

    private static String eventJson(UUID transferId, TransferCommand cmd, String reason) {
        return "{\"transferId\":\"" + transferId + "\",\"fromAccountId\":\"" + cmd.fromAccountId()
                + "\",\"toAccountId\":\"" + cmd.toAccountId() + "\",\"amountMinor\":" + cmd.amountMinor()
                + ",\"currency\":\"" + cmd.currency() + "\""
                + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + "}";
    }
}
