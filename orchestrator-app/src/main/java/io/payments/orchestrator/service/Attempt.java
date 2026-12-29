package io.payments.orchestrator.service;

public record Attempt(
        String psp,
        AttemptOutcome outcome,
        String errorClass,
        long latencyMs) {

    public boolean success() {
        return outcome == AttemptOutcome.SUCCESS;
    }
}
