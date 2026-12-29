package io.payments.orchestrator.service;

import io.payments.core.FailureReason;
import io.payments.orchestrator.config.AppProperties;
import io.payments.orchestrator.psp.AuthorizeRequest;
import io.payments.orchestrator.psp.PspGateway;
import io.payments.orchestrator.psp.PspResult;
import io.payments.orchestrator.psp.PspSettlements;
import io.payments.orchestrator.psp.PspStatus;
import io.payments.orchestrator.psp.RefundResult;
import io.payments.orchestrator.psp.RefundStatus;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class FailoverServiceTest {

    private final FakeGateway gateway = new FakeGateway();
    private final FailoverService failover = new FailoverService(gateway, properties(), millis -> { });

    private static AppProperties properties() {
        return new AppProperties(
                new AppProperties.Auth(Map.of("merchant-a", "key-a")),
                new AppProperties.Psp("http://localhost:8081",
                        List.of("psp-a", "psp-b", "psp-c"),
                        300, 800, 2, 0.05, "SUCCESS_RATE",
                        20, 0.5, 30_000, 3, 60, 100),
                new AppProperties.Reconciliation(true, 5000, 10, 50),
                new AppProperties.Anomaly(true, 10_000, 0.3, 2.5),
                null);
    }

    @Test
    void succeedsOnFirstPsp() {
        gateway.authorize("psp-a", new PspResult.Success("ref-a"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isTrue();
        assertThat(result.psp()).isEqualTo("psp-a");
        assertThat(result.attempts()).hasSize(1);
        assertThat(gateway.authorizeCalls).containsExactly("psp-a");
    }

    @Test
    void technicalFailureFailsOverToNextPsp() {
        gateway.authorize("psp-a", new PspResult.Technical("500"));
        gateway.authorize("psp-b", new PspResult.Success("ref-b"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isTrue();
        assertThat(result.psp()).isEqualTo("psp-b");
        assertThat(result.attempts()).extracting(Attempt::errorClass)
                .containsExactly("TECHNICAL", null);
        assertThat(gateway.authorizeCalls).containsExactly("psp-a", "psp-b");
    }

    @Test
    void hardDeclineIsNeverRetried() {
        gateway.authorize("psp-a", new PspResult.Decline(FailureReason.HARD_DECLINE, "no funds"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isFalse();
        assertThat(result.failureReason()).isEqualTo(FailureReason.HARD_DECLINE);
        assertThat(gateway.authorizeCalls).containsExactly("psp-a");
    }

    @Test
    void softDeclineGetsExactlyOneRetry() {
        gateway.authorize("psp-a", new PspResult.Decline(FailureReason.SOFT_DECLINE, "issuer down"));
        gateway.authorize("psp-b", new PspResult.Decline(FailureReason.SOFT_DECLINE, "issuer down"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isFalse();
        assertThat(result.failureReason()).isEqualTo(FailureReason.SOFT_DECLINE);
        assertThat(gateway.authorizeCalls).containsExactly("psp-a", "psp-b");
    }

    @Test
    void timeoutWithChargedStatusBecomesSuccessWithoutFailover() {
        gateway.authorize("psp-a", new PspResult.Timeout("read timed out"));
        gateway.status("psp-a", new PspStatus.Charged("ref-a"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isTrue();
        assertThat(result.psp()).isEqualTo("psp-a");
        assertThat(result.attempts()).extracting(Attempt::errorClass)
                .containsExactly("TIMEOUT_RECOVERED");
        assertThat(gateway.authorizeCalls).containsExactly("psp-a");
        assertThat(gateway.statusCalls).containsExactly("psp-a");
    }

    @Test
    void timeoutConfirmedNotChargedFailsOver() {
        gateway.authorize("psp-a", new PspResult.Timeout("read timed out"));
        gateway.status("psp-a", new PspStatus.NotCharged());
        gateway.authorize("psp-b", new PspResult.Success("ref-b"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isTrue();
        assertThat(result.psp()).isEqualTo("psp-b");
        assertThat(gateway.authorizeCalls).containsExactly("psp-a", "psp-b");
    }

    @Test
    void timeoutWithUnknownStatusDoesNotRetryToAvoidDoubleCharge() {
        gateway.authorize("psp-a", new PspResult.Timeout("read timed out"));
        gateway.status("psp-a", new PspStatus.Unknown("status endpoint also down"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isFalse();
        assertThat(result.failureReason()).isEqualTo(FailureReason.TECHNICAL);
        assertThat(result.reconcileRequired()).isTrue();
        assertThat(gateway.authorizeCalls).containsExactly("psp-a");
    }

    @Test
    void stopsAfterTwoRetries() {
        gateway.authorize("psp-a", new PspResult.Technical("500"));
        gateway.authorize("psp-b", new PspResult.Technical("500"));
        gateway.authorize("psp-c", new PspResult.Technical("500"));

        ExecutionResult result = run(List.of("psp-a", "psp-b", "psp-c"));

        assertThat(result.success()).isFalse();
        assertThat(result.attempts()).hasSize(3);
        assertThat(gateway.authorizeCalls).containsExactly("psp-a", "psp-b", "psp-c");
    }

    private ExecutionResult run(List<String> route) {
        return failover.execute(route, UUID.randomUUID(), 1999, "INR", "tok_test");
    }

    private static final class FakeGateway implements PspGateway {

        private final Map<String, Deque<PspResult>> authorizeResults = new HashMap<>();
        private final Map<String, PspStatus> statusResults = new HashMap<>();
        private final List<String> authorizeCalls = new ArrayList<>();
        private final List<String> statusCalls = new ArrayList<>();

        void authorize(String psp, PspResult result) {
            authorizeResults.computeIfAbsent(psp, ignored -> new ArrayDeque<>()).add(result);
        }

        void status(String psp, PspStatus result) {
            statusResults.put(psp, result);
        }

        @Override
        public PspResult authorize(String psp, AuthorizeRequest request) {
            authorizeCalls.add(psp);
            Deque<PspResult> queue = authorizeResults.get(psp);
            if (queue == null || queue.isEmpty()) {
                return new PspResult.Success("default-ref-" + psp);
            }
            return queue.removeFirst();
        }

        @Override
        public PspStatus status(String psp, UUID paymentId) {
            statusCalls.add(psp);
            return statusResults.getOrDefault(psp, new PspStatus.Unknown("no scripted status"));
        }

        @Override
        public RefundResult refund(String psp, UUID paymentId, long amountMinor, String currency, String methodToken) {
            return new RefundResult.Success("default-refund-" + psp);
        }

        @Override
        public RefundStatus refundStatus(String psp, UUID paymentId) {
            return new RefundStatus.Refunded("default-refund-" + psp);
        }

        @Override
        public PspSettlements settlements(String psp) {
            return new PspSettlements.Unavailable(psp, "not scripted");
        }
    }
}
