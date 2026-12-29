package io.payments.simulator.admin;

public record ChaosUpdateRequest(
        String psp,
        Double failureRate,
        Long latencyMs,
        Double timeoutRate,
        Boolean down) {
}
