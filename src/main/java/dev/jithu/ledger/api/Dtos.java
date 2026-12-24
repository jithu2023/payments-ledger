package dev.jithu.ledger.api;

import dev.jithu.ledger.domain.Account;
import dev.jithu.ledger.domain.LedgerEntry;
import dev.jithu.ledger.domain.Transfer;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies. Kept separate from the domain so the API can evolve on its own. */
public final class Dtos {

    private Dtos() {
    }

    public record OpenAccountRequest(@NotBlank @Size(max = 200) String owner, @NotBlank String currency) {
    }

    public record DepositRequest(@NotNull @Positive Long amountMinor) {
    }

    public record TransferRequest(@NotNull UUID fromAccountId, @NotNull UUID toAccountId,
                                  @NotNull @Positive Long amountMinor, @NotBlank String currency) {
    }

    public record AccountResponse(UUID id, String owner, String currency, long balanceMinor, Instant createdAt) {
        static AccountResponse of(Account a) {
            return new AccountResponse(a.id(), a.owner(), a.currency(), a.balanceMinor(), a.createdAt());
        }
    }

    public record EntryResponse(long id, UUID transferId, UUID accountId, long amountMinor, long balanceAfter,
                                Instant createdAt) {
        static EntryResponse of(LedgerEntry e) {
            return new EntryResponse(e.id(), e.transferId(), e.accountId(), e.amountMinor(), e.balanceAfter(),
                    e.createdAt());
        }
    }

    public record StatementResponse(UUID accountId, List<EntryResponse> entries, Long nextBeforeId) {
    }

    public record TransferResponse(UUID id, UUID fromAccountId, UUID toAccountId, long amountMinor,
                                   String currency, String status, String failureReason, Instant createdAt) {
        static TransferResponse of(Transfer t) {
            return new TransferResponse(t.id(), t.fromAccountId(), t.toAccountId(), t.amountMinor(), t.currency(),
                    t.status().name(), t.failureReason(), t.createdAt());
        }
    }
}
