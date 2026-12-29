package io.payments.orchestrator.service;

import io.payments.core.routing.CircuitState;
import io.payments.orchestrator.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory circuit breakers, one per PSP.
 *
 * <p>Open when failure rate exceeds the threshold over at least N attempts.
 * After the cool-down the breaker becomes half-open and lets a few probes through.
 * Hard declines are ignored: they say something about the customer, not the PSP.
 */
@Component
public class BreakerRegistry {

    private static final Logger log = LoggerFactory.getLogger(BreakerRegistry.class);

    private final AppProperties properties;
    private final Clock clock;
    private final Map<String, Breaker> breakers = new ConcurrentHashMap<>();

    public BreakerRegistry(AppProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public CircuitState state(String psp) {
        return breaker(psp).state();
    }

    public boolean isAvailable(String psp) {
        return breaker(psp).isAvailable();
    }

    public void record(String psp, Attempt attempt) {
        breaker(psp).record(attempt);
    }

    public int stateCode(String psp) {
        return switch (state(psp)) {
            case CLOSED -> 0;
            case HALF_OPEN -> 1;
            case OPEN -> 2;
        };
    }

    private Breaker breaker(String psp) {
        return breakers.computeIfAbsent(psp, ignored -> new Breaker(psp, properties.psp(), clock));
    }

    private record Outcome(Instant at, boolean success) {
    }

    private static final class Breaker {

        private final String psp;
        private final AppProperties.Psp config;
        private final Clock clock;
        private final Deque<Outcome> window = new ArrayDeque<>();

        private CircuitState state = CircuitState.CLOSED;
        private Instant openedAt;
        private int probesSent;
        private int probesSucceeded;

        private Breaker(String psp, AppProperties.Psp config, Clock clock) {
            this.psp = psp;
            this.config = config;
            this.clock = clock;
        }

        synchronized CircuitState state() {
            refresh();
            return state;
        }

        synchronized boolean isAvailable() {
            refresh();
            return switch (state) {
                case CLOSED -> true;
                case HALF_OPEN -> probesSent < config.breakerProbeCount();
                case OPEN -> false;
            };
        }

        synchronized void record(Attempt attempt) {
            refresh();
            if ("HARD_DECLINE".equals(attempt.errorClass())) {
                return;
            }

            boolean success = attempt.outcome() == AttemptOutcome.SUCCESS;

            if (state == CircuitState.HALF_OPEN) {
                probesSent++;
                if (success) {
                    probesSucceeded++;
                } else {
                    open();
                    return;
                }
                if (probesSent >= config.breakerProbeCount() && probesSucceeded == probesSent) {
                    close();
                }
                return;
            }

            if (state == CircuitState.OPEN) {
                return;
            }

            Instant now = clock.instant();
            window.addLast(new Outcome(now, success));
            Instant cutoff = now.minusSeconds(config.statsWindowSeconds());
            while (!window.isEmpty() && window.peekFirst().at().isBefore(cutoff)) {
                window.removeFirst();
            }
            while (window.size() > 100) {
                window.removeFirst();
            }

            if (window.size() >= config.breakerMinAttempts()) {
                long failures = window.stream().filter(outcome -> !outcome.success()).count();
                if ((double) failures / window.size() > config.breakerFailureThreshold()) {
                    open();
                }
            }
        }

        private void refresh() {
            if (state == CircuitState.OPEN && openedAt != null
                    && !clock.instant().isBefore(openedAt.plusMillis(config.breakerOpenMs()))) {
                state = CircuitState.HALF_OPEN;
                probesSent = 0;
                probesSucceeded = 0;
                log.info("circuit breaker HALF_OPEN psp={}", psp);
            }
        }

        private void open() {
            state = CircuitState.OPEN;
            openedAt = clock.instant();
            probesSent = 0;
            probesSucceeded = 0;
            log.warn("circuit breaker OPEN psp={}", psp);
        }

        private void close() {
            state = CircuitState.CLOSED;
            openedAt = null;
            probesSent = 0;
            probesSucceeded = 0;
            window.clear();
            log.info("circuit breaker CLOSED psp={}", psp);
        }
    }
}
