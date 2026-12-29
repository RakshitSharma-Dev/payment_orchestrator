package io.payments.simulator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "simulator")
public record SimulatorProperties(
        List<String> psps,
        double defaultFailureRate,
        long defaultLatencyMs,
        long timeoutDelayMs) {

    public SimulatorProperties {
        if (psps == null || psps.isEmpty()) {
            psps = List.of("psp-a", "psp-b", "psp-c");
        }
        if (defaultFailureRate < 0 || defaultFailureRate > 1) {
            defaultFailureRate = 0.02;
        }
        if (defaultLatencyMs < 0) {
            defaultLatencyMs = 0;
        }
        if (timeoutDelayMs <= 0) {
            timeoutDelayMs = 3000;
        }
    }
}
