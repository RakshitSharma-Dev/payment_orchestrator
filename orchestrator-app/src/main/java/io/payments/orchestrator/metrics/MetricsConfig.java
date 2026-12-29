package io.payments.orchestrator.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.payments.orchestrator.config.AppProperties;
import io.payments.orchestrator.persistence.PaymentRepository;
import io.payments.orchestrator.service.BreakerRegistry;
import io.payments.orchestrator.service.RouterService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Configuration
public class MetricsConfig {

    @Bean
    public Timer paymentLatencyTimer(MeterRegistry registry) {
        return Timer.builder("payment.latency")
                .description("End-to-end payment processing latency, including retries")
                .publishPercentileHistogram()
                .serviceLevelObjectives(
                        Duration.ofMillis(10),
                        Duration.ofMillis(25),
                        Duration.ofMillis(50),
                        Duration.ofMillis(100),
                        Duration.ofMillis(200),
                        Duration.ofMillis(500),
                        Duration.ofMillis(1000),
                        Duration.ofMillis(2000))
                .register(registry);
    }

    @Bean
    public MeterBinder pspGauges(RouterService router, BreakerRegistry breakers, AppProperties properties) {
        return registry -> {
            for (String psp : properties.psp().names()) {
                Gauge.builder("psp.success.rate", router, service -> service.successRate(psp))
                        .description("Rolling success rate per PSP")
                        .tag("psp", psp)
                        .register(registry);

                Gauge.builder("psp.circuit.breaker.state", breakers, service -> service.stateCode(psp))
                        .description("0=closed, 1=half-open, 2=open")
                        .tag("psp", psp)
                        .register(registry);
            }
        };
    }

    @Bean
    public MeterBinder pendingPaymentsGauges(PaymentRepository repository) {
        return registry -> {
            Gauge.builder("payments.pending", repository,
                            r -> (double) r.countByStatus("PENDING"))
                    .description("Payments awaiting authorization reconciliation")
                    .register(registry);

            Gauge.builder("payments.refund.pending", repository,
                            r -> (double) r.countByStatus("REFUND_PENDING"))
                    .description("Refunds awaiting PSP confirmation")
                    .register(registry);
        };
    }
}
