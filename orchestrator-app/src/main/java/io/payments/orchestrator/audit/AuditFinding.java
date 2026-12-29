package io.payments.orchestrator.audit;

import java.util.UUID;

public record AuditFinding(
        String psp,
        UUID paymentId,
        DiscrepancyType type,
        Long localAmountMinor,
        Long settlementAmountMinor,
        String detail) {
}
