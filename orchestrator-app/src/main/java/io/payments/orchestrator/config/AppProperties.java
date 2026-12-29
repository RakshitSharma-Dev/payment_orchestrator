package io.payments.orchestrator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "app")
public record AppProperties(Auth auth, Psp psp, Reconciliation reconciliation, Anomaly anomaly, Audit audit) {

    public AppProperties {
        if (reconciliation == null) {
            reconciliation = new Reconciliation(true, 5000, 10, 50);
        }
        if (anomaly == null) {
            anomaly = new Anomaly(true, 10000, 0.3, 2.5);
        }
        if (audit == null) {
            audit = new Audit(true, 300_000);
        }
    }

    public record Auth(Map<String, String> merchants) {
        public Auth {
            if (merchants == null) {
                merchants = Map.of();
            }
        }
    }

    public record Psp(
            String simulatorUrl,
            List<String> names,
            int connectTimeoutMs,
            int readTimeoutMs,
            int maxRetries,
            double explorationShare,
            String routingStrategy,
            int breakerMinAttempts,
            double breakerFailureThreshold,
            long breakerOpenMs,
            int breakerProbeCount,
            int statsWindowSeconds,
            int statsMaxAttempts) {

        public Psp {
            if (simulatorUrl == null || simulatorUrl.isBlank()) {
                simulatorUrl = "http://localhost:8081";
            }
            if (names == null || names.isEmpty()) {
                names = List.of("psp-a", "psp-b", "psp-c");
            }
            if (connectTimeoutMs <= 0) {
                connectTimeoutMs = 300;
            }
            if (readTimeoutMs <= 0) {
                readTimeoutMs = 800;
            }
            if (maxRetries < 0) {
                maxRetries = 2;
            }
            if (explorationShare < 0 || explorationShare > 1) {
                explorationShare = 0.05;
            }
            if (routingStrategy == null || routingStrategy.isBlank()) {
                routingStrategy = "SUCCESS_RATE";
            }
            if (breakerMinAttempts <= 0) {
                breakerMinAttempts = 20;
            }
            if (breakerFailureThreshold <= 0 || breakerFailureThreshold >= 1) {
                breakerFailureThreshold = 0.5;
            }
            if (breakerOpenMs <= 0) {
                breakerOpenMs = 30_000;
            }
            if (breakerProbeCount <= 0) {
                breakerProbeCount = 3;
            }
            if (statsWindowSeconds <= 0) {
                statsWindowSeconds = 60;
            }
            if (statsMaxAttempts <= 0) {
                statsMaxAttempts = 100;
            }
        }
    }

    public record Reconciliation(boolean enabled, long intervalMs, long minAgeSeconds, int batchSize) {

        public Reconciliation {
            if (intervalMs <= 0) {
                intervalMs = 5000;
            }
            if (minAgeSeconds <= 0) {
                minAgeSeconds = 10;
            }
            if (batchSize <= 0) {
                batchSize = 50;
            }
        }
    }

    public record Audit(boolean enabled, long intervalMs) {

        public Audit {
            if (intervalMs <= 0) {
                intervalMs = 300_000;
            }
        }
    }

    /**
     * EWMA anomaly-detection configuration.
     *
     * @param enabled          whether the detector is active
     * @param checkIntervalMs  how often to sample PSP stats and run EWMA
     * @param alpha            EWMA smoothing factor (0 < α ≤ 1); higher = more reactive
     * @param zThreshold       number of standard deviations below EWMA to trigger an alert
     */
    public record Anomaly(boolean enabled, long checkIntervalMs, double alpha, double zThreshold) {

        public Anomaly {
            if (checkIntervalMs <= 0) {
                checkIntervalMs = 10_000;
            }
            if (alpha <= 0 || alpha > 1) {
                alpha = 0.3;
            }
            if (zThreshold <= 0) {
                zThreshold = 2.5;
            }
        }
    }
}
