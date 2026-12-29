package io.payments.orchestrator.audit;

import java.util.List;

public record AuditReport(AuditRun run, List<AuditDiscrepancy> discrepancies) {
}
