package io.payments.orchestrator.persistence;

import java.time.Instant;
import java.util.UUID;

public record AttemptRow(
        UUID id,
        UUID paymentId,
        String psp,
        String outcome,
        String errorClass,
        int latencyMs,
        Instant createdAt) {
}
