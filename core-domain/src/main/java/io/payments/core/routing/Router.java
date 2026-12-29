package io.payments.core.routing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure routing decision.
 *
 * <p>Eligible PSPs are ranked by success rate (desc) and then p95 latency (asc).
 * A small deterministic exploration share moves a lower-ranked PSP to the front
 * so a recovered PSP gets noticed. The caller supplies the random roll, which
 * keeps this function pure and trivially testable.
 */
public final class Router {

    private static final Comparator<PspStats> RANKING =
            Comparator.comparingDouble(PspStats::successRate).reversed()
                    .thenComparingDouble(PspStats::p95LatencyMs)
                    .thenComparing(PspStats::psp);

    private Router() {
    }

    public static List<String> order(List<PspStats> stats, double explorationRoll, double explorationShare) {
        List<PspStats> eligible = stats.stream()
                .filter(PspStats::eligible)
                .sorted(RANKING)
                .toList();

        if (eligible.isEmpty()) {
            return List.of();
        }
        if (eligible.size() == 1 || explorationShare <= 0 || explorationRoll < 0 || explorationRoll >= explorationShare) {
            return eligible.stream().map(PspStats::psp).toList();
        }

        List<PspStats> reordered = new ArrayList<>(eligible);
        int index = 1 + (int) ((explorationRoll / explorationShare) * (eligible.size() - 1));
        index = Math.min(index, reordered.size() - 1);
        PspStats explorer = reordered.remove(index);
        reordered.add(0, explorer);
        return reordered.stream().map(PspStats::psp).toList();
    }

    /**
     * Last-resort ordering when every breaker is open. Used so a total PSP outage
     * fails fast instead of hanging; traffic still goes to the least-bad PSP.
     */
    public static List<String> fallbackOrder(List<PspStats> stats) {
        return stats.stream()
                .sorted(RANKING)
                .map(PspStats::psp)
                .toList();
    }
}
