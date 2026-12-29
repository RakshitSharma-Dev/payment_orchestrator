package io.payments.orchestrator.audit;

import java.time.Instant;
import java.util.UUID;

public record AuditRun(
        UUID id,
        Instant startedAt,
        Instant completedAt,
        AuditStatus status,
        int pspCount,
        int paymentCount,
        int settlementCount,
        int discrepancyCount,
        String detail) {
}
