package io.payments.core.routing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Thompson-sampling (Beta-Bernoulli bandit) router.
 *
 * <p>For each eligible PSP we model the success probability as a
 * Beta(α, β) distribution where:
 * <ul>
 *   <li>α = successes + 1  (Jeffreys prior: 0.5; using 1 for simplicity)</li>
 *   <li>β = failures  + 1</li>
 * </ul>
 *
 * <p>We draw one sample per PSP and rank by the sampled value (desc).
 * This naturally balances exploration vs exploitation: a cold PSP
 * (wide Beta) is promoted more often; a healthy PSP (narrow Beta near 1)
 * stays near the top.
 *
 * <p>As a secondary tie-breaker we sort by p95 latency ascending.
 * Open circuit-breakers are excluded exactly as in {@link Router}.
 *
 * <p>The caller supplies the {@link RandomGenerator} so the function
 * stays pure and deterministic in tests.
 */
public final class ThompsonRouter {

    private ThompsonRouter() {
    }

    /**
     * Returns a PSP ordering using Thompson sampling.
     *
     * @param stats   snapshot of per-PSP counters and breaker state
     * @param random  caller-supplied random source (use {@code ThreadLocalRandom.current()} in prod)
     * @return ordered list of PSP names, best candidate first; empty when all breakers are open
     */
    public static List<String> order(List<PspStats> stats, RandomGenerator random) {
        List<Candidate> eligible = new ArrayList<>();
        for (PspStats s : stats) {
            if (!s.eligible()) {
                continue;
            }
            double sample = sampleBeta(s.successes() + 1, s.failures() + 1, random);
            eligible.add(new Candidate(s.psp(), sample, s.p95LatencyMs()));
        }

        if (eligible.isEmpty()) {
            return List.of();
        }

        eligible.sort(
                Comparator.comparingDouble(Candidate::sample).reversed()
                        .thenComparingDouble(Candidate::p95LatencyMs));

        return eligible.stream().map(Candidate::psp).toList();
    }

    /**
     * Last-resort ordering when every breaker is open — same contract as
     * {@link Router#fallbackOrder(List)}.
     */
    public static List<String> fallbackOrder(List<PspStats> stats, RandomGenerator random) {
        List<Candidate> all = new ArrayList<>();
        for (PspStats s : stats) {
            double sample = sampleBeta(s.successes() + 1, s.failures() + 1, random);
            all.add(new Candidate(s.psp(), sample, s.p95LatencyMs()));
        }
        all.sort(Comparator.comparingDouble(Candidate::sample).reversed()
                .thenComparingDouble(Candidate::p95LatencyMs));
        return all.stream().map(Candidate::psp).toList();
    }

    /**
     * Samples from Beta(α, β) using the Johnk method via two Gamma(1,1)=Exp(1)
     * variates. This avoids a dependency on Apache Commons Math while keeping
     * the implementation self-contained in core-domain (no framework imports).
     *
     * <p>For α = β = 1 (uniform/no data) the sample is U(0,1); for large α with
     * small β the sample clusters near 1 (high success); vice-versa near 0.
     */
    static double sampleBeta(int alpha, int beta, RandomGenerator random) {
        // Gamma(α,1) via sum of α exponentials (alpha and beta are small integers here)
        double x = sampleGamma(alpha, random);
        double y = sampleGamma(beta, random);
        double sum = x + y;
        return sum == 0 ? 0.5 : x / sum;
    }

    private static double sampleGamma(int shape, RandomGenerator random) {
        // Gamma(k,1) = sum of k independent Exp(1) = -ln(U1*U2*...*Uk)
        double product = 1.0;
        for (int i = 0; i < shape; i++) {
            double u = random.nextDouble();
            if (u == 0) {
                u = Double.MIN_VALUE;
            }
            product *= u;
        }
        return -Math.log(product);
    }

    private record Candidate(String psp, double sample, double p95LatencyMs) {
    }
}
