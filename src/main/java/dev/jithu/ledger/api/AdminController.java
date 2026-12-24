package dev.jithu.ledger.api;

import dev.jithu.ledger.service.ReconciliationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin")
public class AdminController {

    private final ReconciliationService reconciliation;

    public AdminController(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    /** 200 when every invariant holds, 500 when the ledger is inconsistent (so monitoring can alert on it). */
    @GetMapping("/reconciliation")
    public ResponseEntity<ReconciliationService.Report> reconcile() {
        ReconciliationService.Report report = reconciliation.run();
        return ResponseEntity.status(report.ok() ? 200 : 500).body(report);
    }
}
