package io.payments.orchestrator.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.payments.core.Authorized;
import io.payments.core.Captured;
import io.payments.core.Created;
import io.payments.core.FailureReason;
import io.payments.core.PaymentEvent;
import io.payments.core.PaymentMachine;
import io.payments.core.PaymentState;
import io.payments.core.ledger.LedgerEntries;
import io.payments.orchestrator.api.CreatePaymentRequest;
import io.payments.orchestrator.api.PaymentResponse;
import io.payments.orchestrator.persistence.AttemptRow;
import io.payments.orchestrator.persistence.PaymentRepository;
import io.payments.orchestrator.persistence.PaymentRow;
import io.payments.orchestrator.psp.PspGateway;
import io.payments.orchestrator.psp.RefundResult;
import io.payments.orchestrator.webhook.WebhookDeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final PaymentRepository repository;
    private final RouterService router;
    private final FailoverService failover;
    private final BreakerRegistry breakers;
    private final PspGateway gateway;
    private final TransactionTemplate transaction;
    private final MeterRegistry meter;
    private final Timer paymentLatency;
    private final WebhookDeliveryService webhooks;

    public PaymentService(
            PaymentRepository repository,
            RouterService router,
            FailoverService failover,
            BreakerRegistry breakers,
            PspGateway gateway,
            TransactionTemplate transaction,
            MeterRegistry meter,
            Timer paymentLatency,
            WebhookDeliveryService webhooks) {
        this.repository = repository;
        this.router = router;
        this.failover = failover;
        this.breakers = breakers;
        this.gateway = gateway;
        this.transaction = transaction;
        this.meter = meter;
        this.paymentLatency = paymentLatency;
        this.webhooks = webhooks;
    }

    public CreateResult create(String merchantId, String idempotencyKey, CreatePaymentRequest request) {
        validate(merchantId, request);

        String currency = request.currency().toUpperCase(Locale.ROOT);
        String requestHash = requestHash(merchantId, request.amountMinor(), currency, request.methodToken());
        UUID id = UUID.randomUUID();

        UUID inserted = repository.insertIfAbsent(
                id, merchantId, request.amountMinor(), currency, request.methodToken(), idempotencyKey, requestHash);

        if (inserted != null) {
            PaymentRow payment = repository.findById(id)
                    .orElseThrow(() -> new PaymentNotFoundException(id));
            process(payment);
            return new CreateResult(true, response(id));
        }

        PaymentRow existing = repository.findByMerchantAndIdempotencyKey(merchantId, idempotencyKey)
                .orElseThrow(() -> new IllegalStateException("Idempotency row disappeared"));
        if (!existing.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key was already used with a different request body");
        }

        awaitSettled(existing.id());
        return new CreateResult(false, response(existing.id()));
    }

    public PaymentResponse get(UUID id, String merchantId) {
        loadOwned(id, merchantId);
        return response(id);
    }

    public PaymentResponse capture(UUID id, String merchantId) {
        PaymentRow payment = loadOwned(id, merchantId);

        if ("CAPTURED".equals(payment.status())) {
            return response(id);
        }
        if (!"AUTHORIZED".equals(payment.status())) {
            throw new IllegalTransitionException("Cannot capture a payment in status " + payment.status());
        }

        String pspRef = requirePspRef(payment);
        PaymentState next = PaymentMachine.apply(
                        new Authorized(pspRef), new PaymentEvent.CaptureRequested())
                .orElseThrow();

        transaction.executeWithoutResult(status -> {
            int updated = repository.updateStatus(id, "AUTHORIZED", next.name(), payment.psp(), pspRef);
            if (updated != 1) {
                throw new IllegalTransitionException("Concurrent capture or refund");
            }
            repository.insertLedger(LedgerEntries.capture(id, payment.amountMinor()));
        });

        meter.counter("payments", "status", "CAPTURED").increment();
        webhooks.publish(payment.merchantId(), id, "payment.captured",
                PaymentEvents.json(id, "CAPTURED"), 5);
        return response(id);
    }

    public PaymentResponse refund(UUID id, String merchantId) {
        PaymentRow payment = loadOwned(id, merchantId);

        if ("REFUNDED".equals(payment.status())) {
            return response(id);
        }
        if ("REFUND_PENDING".equals(payment.status())) {
            return response(id);
        }
        if (!"CAPTURED".equals(payment.status())) {
            throw new IllegalTransitionException("Cannot refund a payment in status " + payment.status());
        }

        String pspRef = requirePspRef(payment);
        if (payment.psp() == null || payment.psp().isBlank()) {
            throw new IllegalStateException("Payment has no PSP");
        }

        PaymentState refunded = PaymentMachine.apply(
                        new Captured(pspRef), new PaymentEvent.RefundRequested())
                .orElseThrow();

        RefundResult result = gateway.refund(
                payment.psp(), payment.id(), payment.amountMinor(), payment.currency(), payment.methodToken());

        switch (result) {
            case RefundResult.Success success -> applyRefund(payment, refunded.name());
            case RefundResult.Timeout timeout -> markRefundPending(payment);
            case RefundResult.Technical technical -> markRefundPending(payment);
            case RefundResult.Decline decline -> throw new RefundRejectedException(
                    "Refund rejected: %s (%s)".formatted(decline.reason(), decline.detail()));
        }

        return response(id);
    }

    private void process(PaymentRow payment) {
        List<String> route = router.route().stream()
                .filter(breakers::isAvailable)
                .toList();

        if (route.isEmpty()) {
            finalizeFailure(payment, FailureReason.TECHNICAL, null, null, List.of());
            return;
        }

        ExecutionResult result;
        try {
            result = failover.execute(
                    route,
                    payment.id(),
                    payment.amountMinor(),
                    payment.currency(),
                    payment.methodToken());
        } catch (RuntimeException e) {
            log.error("Failover execution failed for payment {}", payment.id(), e);
            finalizeFailure(payment, FailureReason.TECHNICAL, null, null, List.of());
            return;
        }

        for (Attempt attempt : result.attempts()) {
            breakers.record(attempt.psp(), attempt);
        }

        if (result.success()) {
            finalizeSuccess(payment, result);
        } else if (result.reconcileRequired()) {
            finalizePending(payment, result);
        } else {
            finalizeFailure(payment, result.failureReason(), result.psp(), result.pspRef(), result.attempts());
        }
    }

    private void finalizeSuccess(PaymentRow payment, ExecutionResult result) {
        PaymentState authorized = PaymentMachine.apply(
                        new Created(), new PaymentEvent.AuthSucceeded(result.pspRef()))
                .orElseThrow();
        PaymentState captured = PaymentMachine.apply(authorized, new PaymentEvent.CaptureRequested())
                .orElseThrow();
        if (!(captured instanceof Captured)) {
            throw new IllegalStateException("Domain machine did not produce CAPTURED");
        }

        transaction.executeWithoutResult(status -> {
            int updated = repository.updateStatus(
                    payment.id(), "CREATED", "CAPTURED", result.psp(), result.pspRef());
            if (updated != 1) {
                throw new IllegalStateException("Payment " + payment.id() + " was already finalized");
            }
            insertAttempts(payment.id(), result.attempts());
            repository.insertLedger(LedgerEntries.capture(payment.id(), payment.amountMinor()));
        });

        recordMetrics("CAPTURED", result.attempts());
        webhooks.publish(payment.merchantId(), payment.id(), "payment.captured",
                PaymentEvents.json(payment.id(), "CAPTURED"), 5);
    }

    private void finalizePending(PaymentRow payment, ExecutionResult result) {
        PaymentState pending = PaymentMachine.apply(
                        new Created(), new PaymentEvent.OutcomeUnknown(result.psp()))
                .orElseThrow();

        transaction.executeWithoutResult(status -> {
            int updated = repository.updateStatus(
                    payment.id(), "CREATED", pending.name(), result.psp(), null);
            if (updated != 1) {
                throw new IllegalStateException("Payment " + payment.id() + " was already finalized");
            }
            insertAttempts(payment.id(), result.attempts());
        });

        recordMetrics(pending.name(), result.attempts());
        log.warn("payment={} outcome unknown on psp={}; parked for reconciliation", payment.id(), result.psp());
    }

    private void applyRefund(PaymentRow payment, String newStatus) {
        transaction.executeWithoutResult(status -> {
            int updated = repository.updateStatus(
                    payment.id(), "CAPTURED", newStatus, payment.psp(), payment.pspRef());
            if (updated != 1) {
                throw new IllegalTransitionException("Concurrent refund");
            }
            repository.insertLedger(LedgerEntries.refund(payment.id(), payment.amountMinor()));
        });

        meter.counter("payments", "status", newStatus).increment();
        webhooks.publish(payment.merchantId(), payment.id(), "payment.refunded",
                PaymentEvents.json(payment.id(), newStatus), 5);
    }

    private void markRefundPending(PaymentRow payment) {
        PaymentState pending = PaymentMachine.apply(
                        new Captured(payment.pspRef()), new PaymentEvent.RefundOutcomeUnknown())
                .orElseThrow();

        transaction.executeWithoutResult(status -> {
            int updated = repository.updateStatus(
                    payment.id(), "CAPTURED", pending.name(), payment.psp(), payment.pspRef());
            if (updated != 1) {
                throw new IllegalTransitionException("Concurrent refund");
            }
        });

        meter.counter("payments", "status", pending.name()).increment();
        log.warn("payment={} refund outcome unknown on psp={}; parked for reconciliation",
                payment.id(), payment.psp());
    }

    private void finalizeFailure(
            PaymentRow payment,
            FailureReason reason,
            String psp,
            String pspRef,
            List<Attempt> attempts) {

        transaction.executeWithoutResult(status -> {
            int updated = repository.updateStatus(payment.id(), "CREATED", "FAILED", psp, pspRef);
            if (updated != 1) {
                return;
            }
            insertAttempts(payment.id(), attempts);
        });

        recordMetrics("FAILED", attempts);
        log.info("payment={} failed reason={} attempts={}", payment.id(), reason, attempts.size());
        webhooks.publish(payment.merchantId(), payment.id(), "payment.failed",
                PaymentEvents.json(payment.id(), "FAILED"), 5);
    }

    private void insertAttempts(UUID paymentId, List<Attempt> attempts) {
        for (Attempt attempt : attempts) {
            repository.insertAttempt(
                    paymentId,
                    attempt.psp(),
                    attempt.outcome().name(),
                    attempt.errorClass(),
                    attempt.latencyMs());
        }
    }

    private void recordMetrics(String status, List<Attempt> attempts) {
        meter.counter("payments", "status", status).increment();

        long totalLatencyMs = 0;
        for (Attempt attempt : attempts) {
            meter.counter("payment.attempts",
                            "psp", attempt.psp(),
                            "outcome", attempt.outcome().name(),
                            "error_class", attempt.errorClass() == null ? "none" : attempt.errorClass())
                    .increment();
            totalLatencyMs += attempt.latencyMs();
        }
        if (!attempts.isEmpty()) {
            paymentLatency.record(Duration.ofMillis(totalLatencyMs));
        }
    }

    private PaymentResponse response(UUID id) {
        PaymentRow payment = repository.findById(id)
                .orElseThrow(() -> new PaymentNotFoundException(id));
        List<AttemptRow> attempts = repository.findAttempts(id);
        return PaymentResponse.from(payment, attempts);
    }

    private PaymentRow loadOwned(UUID id, String merchantId) {
        PaymentRow payment = repository.findById(id)
                .orElseThrow(() -> new PaymentNotFoundException(id));
        if (!payment.merchantId().equals(merchantId)) {
            throw new PaymentNotFoundException(id);
        }
        return payment;
    }

    private void awaitSettled(UUID id) {
        Instant deadline = Instant.now().plusSeconds(5);
        while (Instant.now().isBefore(deadline)) {
            PaymentRow payment = repository.findById(id)
                    .orElseThrow(() -> new PaymentNotFoundException(id));
            if (!"CREATED".equals(payment.status())) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static String requirePspRef(PaymentRow payment) {
        if (payment.pspRef() == null || payment.pspRef().isBlank()) {
            throw new IllegalStateException("Payment has no PSP reference");
        }
        return payment.pspRef();
    }

    private static void validate(String merchantId, CreatePaymentRequest request) {
        if (merchantId == null || merchantId.isBlank()) {
            throw new IllegalArgumentException("merchant_id is required");
        }
        if (request == null) {
            throw new IllegalArgumentException("request body is required");
        }
        if (request.amountMinor() <= 0) {
            throw new IllegalArgumentException("amount_minor must be positive");
        }
        if (request.currency() == null || !request.currency().matches("[A-Za-z]{3}")) {
            throw new IllegalArgumentException("currency must be a 3-letter code");
        }
        if (request.methodToken() == null || request.methodToken().isBlank()) {
            throw new IllegalArgumentException("method_token is required");
        }
        if (request.merchantId() == null || !request.merchantId().equals(merchantId)) {
            throw new IllegalArgumentException("merchant_id does not match the API key");
        }
    }

    private static String requestHash(String merchantId, long amountMinor, String currency, String methodToken) {
        String canonical = merchantId + "|" + amountMinor + "|" + currency + "|" + methodToken;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

}
