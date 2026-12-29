package io.payments.orchestrator.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.payments.orchestrator.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AnomalyDetectorTest {

    private SimpleMeterRegistry meterRegistry;
    private AnomalyDetector detector;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();

        AppProperties.Psp psp = new AppProperties.Psp(
                "http://localhost:8081",
                List.of("psp-a", "psp-b"),
                300, 800, 2, 0.05, "SUCCESS_RATE",
                20, 0.5, 30_000, 3, 60, 100);

        AppProperties.Anomaly anomaly = new AppProperties.Anomaly(true, 10_000, 0.3, 2.5);
        AppProperties.Reconciliation rec = new AppProperties.Reconciliation(false, 5000, 10, 50);
        AppProperties.Auth auth = new AppProperties.Auth(Map.of());

        AppProperties props = new AppProperties(auth, psp, rec, anomaly, null);

        RouterService routerService = mock(RouterService.class);
        when(routerService.snapshot()).thenReturn(List.of());

        detector = new AnomalyDetector(routerService, props, meterRegistry);
    }

    // ── no alert during warmup ──────────────────────────────────────────────

    @Test
    void noAlertDuringWarmup() {
        // Feed 4 observations (warmup = 5) with a sudden drop on tick 4
        for (int i = 0; i < 4; i++) {
            boolean alert = detector.observe("psp-a", i < 3 ? 0.99 : 0.0);
            assertThat(alert).as("tick %d should not alert during warmup", i).isFalse();
        }
    }

    // ── no alert when success rate is stable ────────────────────────────────

    @Test
    void noAlertOnStableRate() {
        for (int i = 0; i < 20; i++) {
            boolean alert = detector.observe("psp-a", 0.98);
            assertThat(alert).isFalse();
        }
    }

    // ── alert fires when rate collapses ─────────────────────────────────────

    @Test
    void alertFiredOnRateCollapse() {
        // Establish a healthy baseline
        for (int i = 0; i < 15; i++) {
            detector.observe("psp-a", 0.98);
        }
        // Sudden collapse to 0%
        boolean alert = detector.observe("psp-a", 0.0);
        assertThat(alert).isTrue();
    }

    // ── no alert on a slight dip within normal variation ────────────────────

    @Test
    void noAlertOnSlightDip() {
        for (int i = 0; i < 15; i++) {
            detector.observe("psp-a", 0.98);
        }
        // 95% → within 2.5 sigma of 98% when sigma is small
        boolean alert = detector.observe("psp-a", 0.95);
        assertThat(alert).isFalse();
    }

    // ── EWMA moves toward the observed value ────────────────────────────────

    @Test
    void ewmaConvergesOnConstantInput() {
        for (int i = 0; i < 50; i++) {
            detector.observe("psp-a", 0.95);
        }
        assertThat(detector.ewma("psp-a")).isBetween(0.945, 0.955);
    }

    // ── metric counter incremented on alert ─────────────────────────────────

    @Test
    void alertCounterIsIncrementedOnAnomaly() {
        for (int i = 0; i < 15; i++) {
            detector.observe("psp-a", 0.98);
        }
        detector.observe("psp-a", 0.0); // triggers alert

        double count = meterRegistry.counter("psp.anomaly.alerts.total", "psp", "psp-a").count();
        assertThat(count).isGreaterThanOrEqualTo(1.0);
    }

    // ── PSPs are independent ────────────────────────────────────────────────

    @Test
    void pspsAreTrackedIndependently() {
        // psp-a stable, psp-b collapsing
        for (int i = 0; i < 15; i++) {
            detector.observe("psp-a", 0.98);
            detector.observe("psp-b", 0.98);
        }
        boolean alertA = detector.observe("psp-a", 0.98); // stable — no alert
        boolean alertB = detector.observe("psp-b", 0.0);  // collapse — alert

        assertThat(alertA).isFalse();
        assertThat(alertB).isTrue();
    }
}
