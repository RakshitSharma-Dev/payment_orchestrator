package io.payments.simulator.chaos;

import io.payments.simulator.config.SimulatorProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runtime-mutable chaos settings per PSP. No restart needed for demos.
 */
@Component
public class ChaosStore {

    private final List<String> knownPsps;
    private final double defaultFailureRate;
    private final long defaultLatencyMs;
    private final Map<String, AtomicReference<ChaosConfig>> configs = new ConcurrentHashMap<>();

    public ChaosStore(SimulatorProperties properties) {
        this.knownPsps = List.copyOf(properties.psps());
        this.defaultFailureRate = properties.defaultFailureRate();
        this.defaultLatencyMs = properties.defaultLatencyMs();
        for (String psp : knownPsps) {
            configs.put(psp, new AtomicReference<>(defaults(psp)));
        }
    }

    public List<String> knownPsps() {
        return knownPsps;
    }

    public void requireKnown(String psp) {
        if (!configs.containsKey(psp)) {
            throw new IllegalArgumentException("Unknown PSP: " + psp);
        }
    }

    public ChaosConfig get(String psp) {
        requireKnown(psp);
        return configs.get(psp).get();
    }

    public ChaosConfig update(String psp, Double failureRate, Long latencyMs, Double timeoutRate, Boolean down) {
        requireKnown(psp);
        return configs.get(psp).updateAndGet(current -> new ChaosConfig(
                psp,
                failureRate == null ? current.failureRate() : failureRate,
                latencyMs == null ? current.latencyMs() : latencyMs,
                timeoutRate == null ? current.timeoutRate() : timeoutRate,
                down == null ? current.down() : down));
    }

    public Map<String, ChaosConfig> snapshot() {
        Map<String, ChaosConfig> result = new LinkedHashMap<>();
        for (String psp : knownPsps) {
            result.put(psp, configs.get(psp).get());
        }
        return result;
    }

    public void reset() {
        for (String psp : knownPsps) {
            configs.get(psp).set(defaults(psp));
        }
    }

    private ChaosConfig defaults(String psp) {
        return new ChaosConfig(psp, defaultFailureRate, defaultLatencyMs, 0.0, false);
    }
}
