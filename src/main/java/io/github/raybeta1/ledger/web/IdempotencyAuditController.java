package io.github.raybeta1.ledger.web;

import io.github.raybeta1.ledger.idempotency.IdempotencyReceiptAudit;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Administrator-only aggregate receipt-storage diagnostics; never returns raw receipt data. */
@RestController
public class IdempotencyAuditController {
    private final IdempotencyReceiptAudit audit;

    public IdempotencyAuditController(IdempotencyReceiptAudit audit) {
        this.audit = audit;
    }

    @GetMapping("/api/admin/ledger/idempotency")
    public IdempotencyReceiptAudit.Report verify() {
        return audit.verify();
    }
}
