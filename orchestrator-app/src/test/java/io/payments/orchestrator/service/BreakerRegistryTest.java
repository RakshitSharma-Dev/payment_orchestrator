package io.payments.orchestrator.service;

import io.payments.core.routing.CircuitState;
import io.payments.orchestrator.config.AppProperties;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BreakerRegistryTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));

    private BreakerRegistry registry() {
        AppProperties properties = new AppProperties(
                new AppProperties.Auth(Map.of("merchant-a", "key-a")),
                new AppProperties.Psp("http://localhost:8081",
                        List.of("psp-a", "psp-b", "psp-c"),
                        300, 800, 2, 0.05, "SUCCESS_RATE",
                        20, 0.5, 30_000, 3, 60, 100),
                new AppProperties.Reconciliation(true, 5000, 10, 50),
                new AppProperties.Anomaly(true, 10_000, 0.3, 2.5),
                null);
        return new BreakerRegistry(properties, clock);
    }

    @Test
    void opensAfterTwentyFailures() {
        BreakerRegistry registry = registry();

        for (int i = 0; i < 19; i++) {
            registry.record("psp-a", failure());
        }
        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.CLOSED);

        registry.record("psp-a", failure());
        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.OPEN);
        assertThat(registry.isAvailable("psp-a")).isFalse();
    }

    @Test
    void hardDeclinesDoNotOpenBreaker() {
        BreakerRegistry registry = registry();

        for (int i = 0; i < 50; i++) {
            registry.record("psp-a", new Attempt("psp-a", AttemptOutcome.FAILED, "HARD_DECLINE", 10));
        }

        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.CLOSED);
    }

    @Test
    void halfOpensAfterCooldownAndClosesAfterProbes() {
        BreakerRegistry registry = registry();
        for (int i = 0; i < 20; i++) {
            registry.record("psp-a", failure());
        }
        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.OPEN);

        clock.advance(Duration.ofSeconds(31));
        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.HALF_OPEN);
        assertThat(registry.isAvailable("psp-a")).isTrue();

        for (int i = 0; i < 3; i++) {
            registry.record("psp-a", success());
        }
        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.CLOSED);
    }

    @Test
    void failedProbeReopensBreaker() {
        BreakerRegistry registry = registry();
        for (int i = 0; i < 20; i++) {
            registry.record("psp-a", failure());
        }
        clock.advance(Duration.ofSeconds(31));
        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.HALF_OPEN);

        registry.record("psp-a", failure());
        assertThat(registry.state("psp-a")).isEqualTo(CircuitState.OPEN);
    }

    private static Attempt failure() {
        return new Attempt("psp-a", AttemptOutcome.ERROR, "TECHNICAL", 10);
    }

    private static Attempt success() {
        return new Attempt("psp-a", AttemptOutcome.SUCCESS, null, 10);
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
