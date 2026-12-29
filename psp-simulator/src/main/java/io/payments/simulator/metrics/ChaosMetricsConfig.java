package io.payments.simulator.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.payments.simulator.chaos.ChaosStore;
import io.payments.simulator.config.SimulatorProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ChaosMetricsConfig {

    @Bean
    public MeterBinder chaosGauges(ChaosStore chaos, SimulatorProperties properties) {
        return registry -> {
            for (String psp : properties.psps()) {
                Gauge.builder("psp.simulated.down", chaos, store -> store.get(psp).down() ? 1 : 0)
                        .description("1 when the simulated PSP is fully down")
                        .tag("psp", psp)
                        .register(registry);

                Gauge.builder("psp.simulated.failure.rate", chaos, store -> store.get(psp).failureRate())
                        .description("Configured random failure rate")
                        .tag("psp", psp)
                        .register(registry);

                Gauge.builder("psp.simulated.timeout.rate", chaos, store -> store.get(psp).timeoutRate())
                        .description("Configured timeout rate")
                        .tag("psp", psp)
                        .register(registry);

                Gauge.builder("psp.simulated.latency", chaos, store -> store.get(psp).latencyMs())
                        .description("Configured simulated latency in milliseconds")
                        .tag("psp", psp)
                        .register(registry);
            }
        };
    }
}
