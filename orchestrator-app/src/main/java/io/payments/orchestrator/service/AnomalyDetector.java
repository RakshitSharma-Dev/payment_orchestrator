package io.payments.orchestrator.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.payments.core.routing.PspStats;
import io.payments.orchestrator.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Monitors per-PSP success rates with an Exponentially Weighted Moving Average
 * (EWMA) and raises alerts when the rate drops far below its own baseline.
 *
 * <h2>Algorithm</h2>
 * <pre>
 *   ewma(t) = α · successRate(t) + (1-α) · ewma(t-1)
 *   σ(t)   = √[ α·(successRate(t) - ewma(t))² + (1-α)·σ(t-1)² ]
 *   anomaly = successRate(t) < ewma(t) - z_threshold · σ(t)
 * </pre>
 *
 * <p>α (smoothing factor) and z_threshold (how many sigma = anomaly) are
 * configurable via {@code app.anomaly.*}.
 *
 * <h2>Metrics exposed</h2>
 * <ul>
 *   <li>{@code psp.anomaly.ewma{psp}} – current EWMA success rate</li>
 *   <li>{@code psp.anomaly.sigma{psp}} – current rolling standard deviation</li>
 *   <li>{@code psp.anomaly.score{psp}} – z-score of latest observation</li>
 *   <li>{@code psp.anomaly.alerts.total{psp}} – cumulative anomaly count</li>
 * </ul>
 */
@Service
public class AnomalyDetector {

    private static final Logger log = LoggerFactory.getLogger(AnomalyDetector.class);

    // Minimum observations before we start flagging anomalies
    private static final int WARMUP_TICKS = 5;

    // Success-rate noise floor (2 percentage points). Without it a single
    // observation after a perfectly stable baseline makes sigma explode and
    // hides a real collapse.
    private static final double MIN_SIGMA = 0.02;

    private final RouterService routerService;
    private final AppProperties properties;
    private final MeterRegistry meter;

    private final Map<String, PspEwma> trackers = new ConcurrentHashMap<>();

    public AnomalyDetector(RouterService routerService, AppProperties properties, MeterRegistry meter) {
        this.routerService = routerService;
        this.properties = properties;
        this.meter = meter;
        // Register gauges for all configured PSPs up-front
        for (String psp : properties.psp().names()) {
            PspEwma tracker = new PspEwma(psp, properties.anomaly().alpha());
            trackers.put(psp, tracker);
            String p = psp;
            Gauge.builder("psp.anomaly.ewma", trackers, m -> m.get(p).ewma)
                    .description("EWMA of PSP success rate").tag("psp", psp).register(meter);
            Gauge.builder("psp.anomaly.sigma", trackers, m -> m.get(p).sigma)
                    .description("Rolling std-dev of PSP success rate").tag("psp", psp).register(meter);
            Gauge.builder("psp.anomaly.score", trackers, m -> m.get(p).lastZScore)
                    .description("Z-score of latest PSP success-rate observation").tag("psp", psp).register(meter);
        }
    }

    @Scheduled(fixedDelayString = "${app.anomaly.check-interval-ms:10000}")
    public void check() {
        if (!properties.anomaly().enabled()) {
            return;
        }
        List<PspStats> snapshot = routerService.snapshot();
        for (PspStats stats : snapshot) {
            observe(stats.psp(), stats.successRate());
        }
    }

    /** Feed a new success-rate observation directly (used in tests). */
    public boolean observe(String psp, double successRate) {
        PspEwma tracker = trackers.computeIfAbsent(psp,
                k -> new PspEwma(k, properties.anomaly().alpha()));
        return tracker.update(successRate, properties.anomaly().zThreshold(), meter);
    }

    public double ewma(String psp) {
        PspEwma t = trackers.get(psp);
        return t == null ? 0.0 : t.ewma;
    }

    public double sigma(String psp) {
        PspEwma t = trackers.get(psp);
        return t == null ? 0.0 : t.sigma;
    }

    // ── inner state ──────────────────────────────────────────────────────────

    private static final class PspEwma {

        final String psp;
        final double alpha;

        double ewma = -1;    // -1 = uninitialized
        double sigma = 0;
        double lastZScore = 0;
        int ticks = 0;

        PspEwma(String psp, double alpha) {
            this.psp = psp;
            this.alpha = alpha;
        }

        /** Returns true if the observation is anomalous. */
        boolean update(double rate, double zThreshold, MeterRegistry meter) {
            ticks++;
            if (ewma < 0) {
                // Cold start: seed both moments from the first observation
                ewma = rate;
                sigma = 0;
                return false;
            }

            double diff = rate - ewma;
            // Score against the previous baseline. Updating sigma first lets a
            // single collapse inflate its own sigma and hide the anomaly.
            double effectiveSigma = Math.max(sigma, MIN_SIGMA);
            lastZScore = diff / effectiveSigma;

            boolean anomalous = ticks >= WARMUP_TICKS
                    && lastZScore < -zThreshold;

            // Now fold this observation into the baseline.
            sigma = Math.sqrt(alpha * diff * diff + (1 - alpha) * sigma * sigma);
            ewma = alpha * rate + (1 - alpha) * ewma;

            if (anomalous) {
                Counter.builder("psp.anomaly.alerts.total")
                        .description("Number of anomalous success-rate observations")
                        .tag("psp", psp)
                        .register(meter)
                        .increment();

                log.warn("[ANOMALY] psp={} successRate={} ewma={} sigma={} z={}",
                        psp,
                        String.format("%.4f", rate),
                        String.format("%.4f", ewma),
                        String.format("%.4f", sigma),
                        String.format("%.2f", lastZScore));
            }

            return anomalous;
        }
    }
}
