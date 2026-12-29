package io.payments.orchestrator.api;

import io.payments.orchestrator.audit.AuditReport;
import io.payments.orchestrator.audit.ReconciliationAuditRepository;
import io.payments.orchestrator.audit.ReconciliationAuditService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Inspect the latest settlement audit or trigger one on demand.
 */
@RestController
@RequestMapping("/admin/audit")
public class AuditAdminController {

    private final ReconciliationAuditService audit;
    private final ReconciliationAuditRepository repository;

    public AuditAdminController(ReconciliationAuditService audit, ReconciliationAuditRepository repository) {
        this.audit = audit;
        this.repository = repository;
    }

    @GetMapping
    public ResponseEntity<AuditReport> latest() {
        return repository.findLatestRun()
                .map(run -> ResponseEntity.ok(new AuditReport(
                        run, repository.findDiscrepancies(run.id()))))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @PostMapping
    public ResponseEntity<AuditReport> runNow() {
        return audit.runNow()
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.<AuditReport>status(HttpStatus.CONFLICT).build());
    }
}
