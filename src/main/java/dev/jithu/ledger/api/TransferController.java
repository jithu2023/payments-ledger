package dev.jithu.ledger.api;

import dev.jithu.ledger.api.Dtos.EntryResponse;
import dev.jithu.ledger.api.Dtos.TransferRequest;
import dev.jithu.ledger.api.Dtos.TransferResponse;
import dev.jithu.ledger.domain.TransferCommand;
import dev.jithu.ledger.domain.TransferStatus;
import dev.jithu.ledger.service.TransferResult;
import dev.jithu.ledger.service.TransferService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/transfers")
public class TransferController {

    public static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final TransferService transfers;

    public TransferController(TransferService transfers) {
        this.transfers = transfers;
    }

    @PostMapping
    public ResponseEntity<TransferResponse> create(@RequestHeader(value = "Idempotency-Key", required = false)
                                                   String idempotencyKey,
                                                   @Valid @RequestBody TransferRequest req) {
        TransferResult result = transfers.transfer(idempotencyKey,
                new TransferCommand(req.fromAccountId(), req.toAccountId(), req.amountMinor(), req.currency()));
        return respond(result);
    }

    @GetMapping("/{id}")
    public TransferResponse get(@PathVariable UUID id) {
        return TransferResponse.of(transfers.get(id));
    }

    @GetMapping("/{id}/entries")
    public List<EntryResponse> entries(@PathVariable UUID id) {
        transfers.get(id);
        return transfers.entriesOf(id).stream().map(EntryResponse::of).toList();
    }

    /**
     * 201 for a new completed transfer, 422 for a rejected one (it is stored, so a retry gets the same answer),
     * and 200 for a replay, flagged with the Idempotent-Replayed header.
     */
    static ResponseEntity<TransferResponse> respond(TransferResult result) {
        TransferResponse body = TransferResponse.of(result.transfer());
        HttpStatus status;
        if (result.transfer().status() == TransferStatus.REJECTED) {
            status = HttpStatus.UNPROCESSABLE_ENTITY;
        } else if (result.replayed()) {
            status = HttpStatus.OK;
        } else {
            status = HttpStatus.CREATED;
        }
        return ResponseEntity.status(status)
                .location(URI.create("/transfers/" + body.id()))
                .header(REPLAYED_HEADER, String.valueOf(result.replayed()))
                .body(body);
    }
}
