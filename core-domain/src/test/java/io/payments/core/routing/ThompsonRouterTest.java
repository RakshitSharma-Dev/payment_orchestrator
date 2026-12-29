package io.payments.core.routing;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;

class ThompsonRouterTest {

    // A seeded RandomGenerator backed by a fixed sequence for deterministic tests.
    // We use a simple LCG so there is no external dependency.
    private static RandomGenerator fixed(double... values) {
        return new RandomGenerator() {
            int idx = 0;

            @Override
            public long nextLong() {
                return 0;
            }

            @Override
            public double nextDouble() {
                return values[idx++ % values.length];
            }
        };
    }

    private static PspStats stats(String psp, int attempts, int successes, double p95, CircuitState state) {
        return new PspStats(psp, attempts, successes, p95, state);
    }

    // ── open breaker excluded ───────────────────────────────────────────────

    @Test
    void openBreakerIsExcluded() {
        List<PspStats> s = List.of(
                stats("psp-a", 100, 99, 10, CircuitState.OPEN),
                stats("psp-b", 100, 70, 20, CircuitState.CLOSED));

        // With any random source, psp-a must never appear
        List<String> order = ThompsonRouter.order(s, fixed(0.5, 0.5, 0.5, 0.5, 0.5));
        assertThat(order).containsExactly("psp-b");
    }

    @Test
    void halfOpenIsEligible() {
        List<PspStats> s = List.of(
                stats("psp-a", 100, 99, 10, CircuitState.HALF_OPEN),
                stats("psp-b", 100, 70, 20, CircuitState.CLOSED));

        List<String> order = ThompsonRouter.order(s, fixed(0.5, 0.5, 0.5, 0.5, 0.5));
        assertThat(order).contains("psp-a");
    }

    @Test
    void emptyWhenAllBreakersOpen() {
        List<PspStats> s = List.of(
                stats("psp-a", 100, 10, 10, CircuitState.OPEN),
                stats("psp-b", 100, 20, 10, CircuitState.OPEN));

        assertThat(ThompsonRouter.order(s, fixed(0.5, 0.5))).isEmpty();
    }

    // ── fallback when all breakers open ─────────────────────────────────────

    @Test
    void fallbackOrderIncludesAllPsps() {
        List<PspStats> s = List.of(
                stats("psp-a", 100, 10, 10, CircuitState.OPEN),
                stats("psp-b", 100, 20, 10, CircuitState.OPEN));

        List<String> fallback = ThompsonRouter.fallbackOrder(s, fixed(0.5, 0.5, 0.5, 0.5));
        assertThat(fallback).containsExactlyInAnyOrder("psp-a", "psp-b");
    }

    // ── Beta sampling sanity checks ──────────────────────────────────────────

    @Test
    void betaSampleIsBetween0And1() {
        // 10 k samples from Beta(1,1) must stay in [0,1]
        RandomGenerator rng = java.util.random.RandomGenerator.getDefault();
        for (int i = 0; i < 10_000; i++) {
            double v = ThompsonRouter.sampleBeta(1, 1, rng);
            assertThat(v).isBetween(0.0, 1.0);
        }
    }

    @Test
    void betaFavoursHighAlphaOverManyTrials() {
        // Beta(90,10) should nearly always sample higher than Beta(10,90).
        RandomGenerator rng = java.util.random.RandomGenerator.getDefault();
        int wins = 0;
        int trials = 10_000;
        for (int i = 0; i < trials; i++) {
            double good = ThompsonRouter.sampleBeta(90, 10, rng);
            double bad = ThompsonRouter.sampleBeta(10, 90, rng);
            if (good > bad) {
                wins++;
            }
        }
        // Expect >98% of the time the high-alpha PSP wins
        assertThat((double) wins / trials).isGreaterThan(0.98);
    }

    // ── cold-start: a new PSP (0 attempts) should get explored ──────────────

    @Test
    void coldStartPspGetsExplored() {
        // psp-b has 0 attempts → Beta(1,1) = uniform → regularly beats psp-a's low rate
        List<PspStats> s = List.of(
                stats("psp-a", 100, 50, 20, CircuitState.CLOSED),  // 50% rate
                stats("psp-b", 0, 0, 0, CircuitState.CLOSED));      // cold

        RandomGenerator rng = java.util.random.RandomGenerator.getDefault();
        int coldFirst = 0;
        for (int i = 0; i < 1_000; i++) {
            List<String> order = ThompsonRouter.order(s, rng);
            if ("psp-b".equals(order.get(0))) {
                coldFirst++;
            }
        }
        // A uniform Beta often beats a 50%-success Beta, so cold PSP should lead ~50%+
        assertThat(coldFirst).isGreaterThan(300);
    }

    // ── result always contains all eligible PSPs ─────────────────────────────

    @Test
    void orderContainsAllEligiblePsps() {
        List<PspStats> s = List.of(
                stats("psp-a", 100, 90, 10, CircuitState.CLOSED),
                stats("psp-b", 100, 70, 20, CircuitState.CLOSED),
                stats("psp-c", 100, 80, 15, CircuitState.OPEN));

        List<String> order = ThompsonRouter.order(s, java.util.random.RandomGenerator.getDefault());
        assertThat(order).containsExactlyInAnyOrder("psp-a", "psp-b");
    }

    // ── property: order is a permutation of eligible PSPs ───────────────────

    @Property(tries = 200)
    void orderIsPermutationOfEligible(
            @ForAll @IntRange(min = 0, max = 100) int attA,
            @ForAll @IntRange(min = 0, max = 100) int attB) {
        int sucA = Math.min(attA, attA);  // 100% success rate for psp-a
        int sucB = attB / 2;              // ~50% for psp-b

        // Guard: successes <= attempts
        PspStats a = new PspStats("psp-a", attA, sucA, 10, CircuitState.CLOSED);
        PspStats b = new PspStats("psp-b", attB, sucB, 20, CircuitState.CLOSED);

        List<String> order = ThompsonRouter.order(
                List.of(a, b), java.util.random.RandomGenerator.getDefault());

        assertThat(order).containsExactlyInAnyOrder("psp-a", "psp-b");
        assertThat(order).hasSize(2);
    }
}
