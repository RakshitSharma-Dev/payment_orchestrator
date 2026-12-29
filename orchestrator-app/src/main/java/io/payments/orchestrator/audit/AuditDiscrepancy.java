package io.payments.orchestrator.audit;

import java.time.Instant;
import java.util.UUID;

public record AuditDiscrepancy(
        UUID id,
        UUID runId,
        String psp,
        UUID paymentId,
        DiscrepancyType type,
        Long localAmountMinor,
        Long settlementAmountMinor,
        String detail,
        Instant createdAt) {
}
