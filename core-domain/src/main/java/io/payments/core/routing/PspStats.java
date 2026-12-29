package io.payments.core.routing;

import java.util.Objects;

/**
 * Immutable snapshot used by the pure router.
 *
 * @param attempts       non-hard-decline attempts in the window
 * @param successes      successful attempts in the window
 * @param p95LatencyMs   p95 latency in the window
 * @param breaker        current breaker state
 */
public record PspStats(
        String psp,
        int attempts,
        int successes,
        double p95LatencyMs,
        CircuitState breaker) {

    public PspStats {
        Objects.requireNonNull(psp, "psp");
        Objects.requireNonNull(breaker, "breaker");
        if (attempts < 0 || successes < 0 || successes > attempts) {
            throw new IllegalArgumentException("invalid attempt counters");
        }
    }

    public double successRate() {
        return attempts == 0 ? 1.0 : (double) successes / attempts;
    }

    /** Number of non-hard-decline failures in the window. */
    public int failures() {
        return attempts - successes;
    }

    public boolean eligible() {
        return breaker != CircuitState.OPEN;
    }
}
