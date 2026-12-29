package io.payments.orchestrator.api;

import io.payments.orchestrator.persistence.AttemptRow;

import java.time.Instant;

public record AttemptResponse(
        String psp,
        String outcome,
        String errorClass,
        int latencyMs,
        Instant createdAt) {

    public static AttemptResponse from(AttemptRow row) {
        return new AttemptResponse(row.psp(), row.outcome(), row.errorClass(), row.latencyMs(), row.createdAt());
    }
}
