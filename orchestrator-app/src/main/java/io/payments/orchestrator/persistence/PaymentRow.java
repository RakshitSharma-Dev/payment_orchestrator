package io.payments.orchestrator.persistence;

import java.time.Instant;
import java.util.UUID;

public record PaymentRow(
        UUID id,
        String merchantId,
        long amountMinor,
        String currency,
        String methodToken,
        String status,
        String psp,
        String pspRef,
        String idempotencyKey,
        String requestHash,
        Instant createdAt,
        Instant updatedAt) {
}
