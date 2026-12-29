package io.payments.orchestrator.persistence;

import java.util.UUID;

public record AuditPaymentRow(
        UUID id,
        String merchantId,
        String status,
        String psp,
        String pspRef,
        long amountMinor,
        long capturedMinor,
        long refundedMinor,
        long netMinor) {
}
