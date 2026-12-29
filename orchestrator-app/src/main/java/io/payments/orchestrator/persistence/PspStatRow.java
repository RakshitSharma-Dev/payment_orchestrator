package io.payments.orchestrator.persistence;

public record PspStatRow(
        String psp,
        long attempts,
        long successes,
        double p95LatencyMs) {
}
