package io.payments.core.routing;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RouterTest {

    private static PspStats stats(String psp, int attempts, int successes, double p95, CircuitState state) {
        return new PspStats(psp, attempts, successes, p95, state);
    }

    @Test
    void picksHighestSuccessRate() {
        List<PspStats> stats = List.of(
                stats("psp-a", 100, 90, 50, CircuitState.CLOSED),
                stats("psp-b", 100, 97, 80, CircuitState.CLOSED),
                stats("psp-c", 100, 95, 40, CircuitState.CLOSED));

        assertThat(Router.order(stats, 0.9, 0.05))
                .containsExactly("psp-b", "psp-c", "psp-a");
    }

    @Test
    void breaksTiesByLowerP95() {
        List<PspStats> stats = List.of(
                stats("psp-a", 100, 95, 90, CircuitState.CLOSED),
                stats("psp-b", 100, 95, 30, CircuitState.CLOSED));

        assertThat(Router.order(stats, 0.9, 0.05).get(0)).isEqualTo("psp-b");
    }

    @Test
    void openBreakerIsExcluded() {
        List<PspStats> stats = List.of(
                stats("psp-a", 100, 99, 10, CircuitState.OPEN),
                stats("psp-b", 100, 90, 50, CircuitState.CLOSED));

        assertThat(Router.order(stats, 0.9, 0.05)).containsExactly("psp-b");
    }

    @Test
    void halfOpenIsEligible() {
        List<PspStats> stats = List.of(
                stats("psp-a", 100, 99, 10, CircuitState.HALF_OPEN),
                stats("psp-b", 100, 90, 50, CircuitState.CLOSED));

        assertThat(Router.order(stats, 0.9, 0.05)).containsExactly("psp-a", "psp-b");
    }

    @Test
    void explorationShareMovesLowerRankedPspToFront() {
        List<PspStats> stats = List.of(
                stats("psp-a", 100, 99, 10, CircuitState.CLOSED),
                stats("psp-b", 100, 95, 20, CircuitState.CLOSED),
                stats("psp-c", 100, 90, 30, CircuitState.CLOSED));

        assertThat(Router.order(stats, 0.0, 0.05).get(0)).isEqualTo("psp-b");
        assertThat(Router.order(stats, 0.049, 0.05).get(0)).isEqualTo("psp-c");
        assertThat(Router.order(stats, 0.05, 0.05).get(0)).isEqualTo("psp-a");
    }

    @Test
    void coldStartPspIsOptimistic() {
        List<PspStats> stats = List.of(
                stats("psp-a", 100, 80, 10, CircuitState.CLOSED),
                stats("psp-b", 0, 0, 0, CircuitState.CLOSED));

        assertThat(Router.order(stats, 0.9, 0.05).get(0)).isEqualTo("psp-b");
    }

    @Test
    void emptyWhenAllBreakersOpen() {
        List<PspStats> stats = List.of(
                stats("psp-a", 100, 10, 10, CircuitState.OPEN),
                stats("psp-b", 100, 20, 10, CircuitState.OPEN));

        assertThat(Router.order(stats, 0.9, 0.05)).isEmpty();
        assertThat(Router.fallbackOrder(stats)).containsExactly("psp-b", "psp-a");
    }
}
