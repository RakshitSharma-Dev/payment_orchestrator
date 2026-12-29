package io.payments.simulator.chaos;

public record ChaosConfig(
        String psp,
        double failureRate,
        long latencyMs,
        double timeoutRate,
        boolean down) {

    public ChaosConfig {
        if (failureRate < 0 || failureRate > 1) {
            throw new IllegalArgumentException("failureRate must be between 0 and 1");
        }
        if (timeoutRate < 0 || timeoutRate > 1) {
            throw new IllegalArgumentException("timeoutRate must be between 0 and 1");
        }
        if (latencyMs < 0) {
            throw new IllegalArgumentException("latencyMs must be >= 0");
        }
    }
}
