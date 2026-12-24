package dev.jithu.ledger.api;

import dev.jithu.ledger.api.Dtos.AccountResponse;
import dev.jithu.ledger.api.Dtos.DepositRequest;
import dev.jithu.ledger.api.Dtos.EntryResponse;
import dev.jithu.ledger.api.Dtos.OpenAccountRequest;
import dev.jithu.ledger.api.Dtos.StatementResponse;
import dev.jithu.ledger.api.Dtos.TransferResponse;
import dev.jithu.ledger.domain.Account;
import dev.jithu.ledger.domain.LedgerEntry;
import dev.jithu.ledger.domain.TransferCommand;
import dev.jithu.ledger.service.AccountService;
import dev.jithu.ledger.service.TransferResult;
import dev.jithu.ledger.service.TransferService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final AccountService accounts;
    private final TransferService transfers;

    public AccountController(AccountService accounts, TransferService transfers) {
        this.accounts = accounts;
        this.transfers = transfers;
    }

    @PostMapping
    public ResponseEntity<AccountResponse> open(@Valid @RequestBody OpenAccountRequest req) {
        Account account = accounts.open(req.owner(), req.currency());
        return ResponseEntity.created(URI.create("/accounts/" + account.id())).body(AccountResponse.of(account));
    }

    @GetMapping("/{id}")
    public AccountResponse get(@PathVariable UUID id) {
        return AccountResponse.of(accounts.get(id));
    }

    @GetMapping("/{id}/entries")
    public StatementResponse entries(@PathVariable UUID id, @RequestParam(required = false) Long beforeId,
                                     @RequestParam(defaultValue = "50") int limit) {
        List<LedgerEntry> page = accounts.statement(id, beforeId, limit);
        Long next = page.isEmpty() ? null : page.get(page.size() - 1).id();
        return new StatementResponse(id, page.stream().map(EntryResponse::of).toList(), next);
    }

    /** A deposit is an ordinary double-entry transfer from the currency's system account. */
    @PostMapping("/{id}/deposits")
    public ResponseEntity<TransferResponse> deposit(@PathVariable UUID id,
                                                    @RequestHeader(value = "Idempotency-Key", required = false)
                                                    String idempotencyKey,
                                                    @Valid @RequestBody DepositRequest req) {
        Account account = accounts.get(id);
        UUID system = accounts.systemAccount(account.currency());
        TransferResult result = transfers.transfer(idempotencyKey,
                new TransferCommand(system, id, req.amountMinor(), account.currency()));
        return TransferController.respond(result);
    }
}
