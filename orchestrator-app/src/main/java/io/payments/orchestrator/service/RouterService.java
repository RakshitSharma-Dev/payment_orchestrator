package io.payments.orchestrator.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.payments.core.routing.PspStats;
import io.payments.core.routing.Router;
import io.payments.core.routing.ThompsonRouter;
import io.payments.orchestrator.cluster.ClusterSettings;
import io.payments.orchestrator.config.AppProperties;
import io.payments.orchestrator.persistence.PaymentRepository;
import io.payments.orchestrator.persistence.PspStatRow;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class RouterService {

    private final PaymentRepository repository;
    private final BreakerRegistry breakers;
    private final AppProperties properties;
    private final MeterRegistry meter;
    private final ClusterSettings settings;
    private final Map<String, PspStats> lastStats = new ConcurrentHashMap<>();

    public RouterService(
            PaymentRepository repository,
            BreakerRegistry breakers,
            AppProperties properties,
            MeterRegistry meter,
            ClusterSettings settings) {
        this.repository = repository;
        this.breakers = breakers;
        this.properties = properties;
        this.meter = meter;
        this.settings = settings;
    }

    public List<String> route() {
        String strategy = activeStrategy();
        List<PspStats> stats = snapshot();
        List<String> ordered = computeOrder(stats, strategy);
        if (ordered.isEmpty()) {
            ordered = computeFallback(stats, strategy);
        }
        if (!ordered.isEmpty()) {
            meter.counter("router.selected",
                    "psp", ordered.get(0),
                    "strategy", strategy).increment();
        }
        return ordered;
    }

    /** Returns the routing strategy shared through Postgres. */
    public String activeStrategy() {
        return settings.routingStrategy(properties.psp().routingStrategy());
    }

    /** Switch strategy for every instance at runtime. */
    public void setStrategy(String strategy) {
        settings.setRoutingStrategy(strategy);
    }

    public List<PspStats> snapshot() {
        Map<String, PspStatRow> rows = repository.loadPspStats(
                properties.psp().statsWindowSeconds(),
                properties.psp().statsMaxAttempts());

        List<PspStats> stats = new ArrayList<>();
        for (String psp : properties.psp().names()) {
            PspStatRow row = rows.getOrDefault(psp, new PspStatRow(psp, 0, 0, 0));
            PspStats snapshot = new PspStats(
                    psp,
                    (int) row.attempts(),
                    (int) row.successes(),
                    row.p95LatencyMs(),
                    breakers.state(psp));
            lastStats.put(psp, snapshot);
            stats.add(snapshot);
        }
        return stats;
    }

    public double successRate(String psp) {
        PspStats stats = lastStats.get(psp);
        return stats == null ? 0.0 : stats.successRate();
    }

    // ── private helpers ──────────────────────────────────────────────────────

    private List<String> computeOrder(List<PspStats> stats, String strategy) {
        if (isThompson(strategy)) {
            return ThompsonRouter.order(stats, ThreadLocalRandom.current());
        }
        double roll = ThreadLocalRandom.current().nextDouble();
        return Router.order(stats, roll, properties.psp().explorationShare());
    }

    private List<String> computeFallback(List<PspStats> stats, String strategy) {
        if (isThompson(strategy)) {
            return ThompsonRouter.fallbackOrder(stats, ThreadLocalRandom.current());
        }
        return Router.fallbackOrder(stats);
    }

    private static boolean isThompson(String strategy) {
        return "THOMPSON".equalsIgnoreCase(strategy);
    }
}

