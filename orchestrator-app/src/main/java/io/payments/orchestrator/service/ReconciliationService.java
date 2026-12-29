package io.payments.orchestrator.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.payments.core.ledger.LedgerEntries;
import io.payments.orchestrator.cluster.ClusterLock;
import io.payments.orchestrator.config.AppProperties;
import io.payments.orchestrator.persistence.PaymentRepository;
import io.payments.orchestrator.persistence.PaymentRow;
import io.payments.orchestrator.psp.PspGateway;
import io.payments.orchestrator.psp.PspStatus;
import io.payments.orchestrator.psp.RefundResult;
import io.payments.orchestrator.psp.RefundStatus;
import io.payments.orchestrator.webhook.WebhookDeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;

/**
 * Resolves payments whose PSP call returned an ambiguous outcome. A payment is
 * only finalised after the PSP confirms what actually happened, so the
 * orchestrator never silently loses a charge or double-charges a customer.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final PaymentRepository repository;
    private final PspGateway gateway;
    private final TransactionTemplate transaction;
    private final MeterRegistry meter;
    private final AppProperties properties;
    private final WebhookDeliveryService webhooks;
    private final ClusterLock clusterLock;

    public ReconciliationService(
            PaymentRepository repository,
            PspGateway gateway,
            TransactionTemplate transaction,
            MeterRegistry meter,
            AppProperties properties,
            WebhookDeliveryService webhooks,
            ClusterLock clusterLock) {
        this.repository = repository;
        this.gateway = gateway;
        this.transaction = transaction;
        this.meter = meter;
        this.properties = properties;
        this.webhooks = webhooks;
        this.clusterLock = clusterLock;
    }

    @Scheduled(fixedDelayString = "${app.reconciliation.interval-ms:5000}")
    public void scheduled() {
        if (!properties.reconciliation().enabled()) {
            return;
        }
        clusterLock.tryRun(ClusterLock.RECONCILIATION,
                properties.reconciliation().intervalMs(), this::runOnce);
    }

    public void runOnce() {
        reconcilePendingPayments();
        reconcilePendingRefunds();
    }

    public void reconcilePendingPayments() {
        Instant cutoff = Instant.now().minusSeconds(properties.reconciliation().minAgeSeconds());
        List<PaymentRow> pending = repository.findReconcilable(
                "PENDING", cutoff, properties.reconciliation().batchSize());

        for (PaymentRow payment : pending) {
            try {
                PspStatus status = gateway.status(payment.psp(), payment.id());
                switch (status) {
                    case PspStatus.Charged charged -> markCharged(payment, charged);
                    case PspStatus.NotCharged ignored -> markNotCharged(payment);
                    case PspStatus.Unknown unknown ->
                            log.debug("still unknown payment={} psp={}: {}",
                                    payment.id(), payment.psp(), unknown.detail());
                }
            } catch (RuntimeException e) {
                log.error("reconciliation failed for payment {}", payment.id(), e);
            }
        }
    }

    private void markCharged(PaymentRow payment, PspStatus.Charged charged) {
        Boolean applied = transaction.execute(status -> {
            int updated = repository.updateStatus(
                    payment.id(), "PENDING", "CAPTURED", payment.psp(), charged.pspRef());
            if (updated != 1) {
                return false;
            }
            repository.insertAttempt(
                    payment.id(), payment.psp(), "SUCCESS", "RECONCILED_CHARGED", 0);
            repository.insertLedger(LedgerEntries.capture(payment.id(), payment.amountMinor()));
            return true;
        });

        if (Boolean.TRUE.equals(applied)) {
            meter.counter("payments.reconciled", "status", "CAPTURED").increment();
            log.info("payment={} reconciled as CAPTURED on psp={} pspRef={}",
                    payment.id(), payment.psp(), charged.pspRef());
            webhooks.publish(payment.merchantId(), payment.id(), "payment.captured",
                    PaymentEvents.json(payment.id(), "CAPTURED"), 5);
        }
    }

    private void markNotCharged(PaymentRow payment) {
        Boolean applied = transaction.execute(status -> {
            int updated = repository.updateStatus(payment.id(), "PENDING", "FAILED", payment.psp(), null);
            if (updated != 1) {
                return false;
            }
            repository.insertAttempt(
                    payment.id(), payment.psp(), "ERROR", "RECONCILED_NOT_CHARGED", 0);
            return true;
        });

        if (Boolean.TRUE.equals(applied)) {
            meter.counter("payments.reconciled", "status", "FAILED").increment();
            log.info("payment={} reconciled as FAILED on psp={} (not charged)", payment.id(), payment.psp());
            webhooks.publish(payment.merchantId(), payment.id(), "payment.failed",
                    PaymentEvents.json(payment.id(), "FAILED"), 5);
        }
    }

    public void reconcilePendingRefunds() {
        Instant cutoff = Instant.now().minusSeconds(properties.reconciliation().minAgeSeconds());
        List<PaymentRow> pending = repository.findReconcilable(
                "REFUND_PENDING", cutoff, properties.reconciliation().batchSize());

        for (PaymentRow payment : pending) {
            try {
                RefundStatus status = gateway.refundStatus(payment.psp(), payment.id());
                switch (status) {
                    case RefundStatus.Refunded refunded -> markRefunded(payment);
                    case RefundStatus.NotRefunded ignored -> retryRefund(payment);
                    case RefundStatus.Unknown unknown ->
                            log.debug("refund still unknown payment={} psp={}: {}",
                                    payment.id(), payment.psp(), unknown.detail());
                }
            } catch (RuntimeException e) {
                log.error("refund reconciliation failed for payment {}", payment.id(), e);
            }
        }
    }

    private void retryRefund(PaymentRow payment) {
        RefundResult result = gateway.refund(
                payment.psp(), payment.id(), payment.amountMinor(), payment.currency(), payment.methodToken());

        switch (result) {
            case RefundResult.Success success -> markRefunded(payment);
            case RefundResult.Timeout timeout ->
                    log.debug("refund retry still ambiguous for payment {}", payment.id());
            case RefundResult.Technical technical ->
                    log.debug("refund retry not confirmed for payment {}: {}", payment.id(), technical.detail());
            case RefundResult.Decline decline -> revertToCaptured(payment, decline);
        }
    }

    private void markRefunded(PaymentRow payment) {
        Boolean applied = transaction.execute(status -> {
            int updated = repository.updateStatus(
                    payment.id(), "REFUND_PENDING", "REFUNDED", payment.psp(), payment.pspRef());
            if (updated != 1) {
                return false;
            }
            repository.insertLedger(LedgerEntries.refund(payment.id(), payment.amountMinor()));
            return true;
        });

        if (Boolean.TRUE.equals(applied)) {
            meter.counter("payments.reconciled", "status", "REFUNDED").increment();
            log.info("payment={} refund reconciled on psp={}", payment.id(), payment.psp());
            webhooks.publish(payment.merchantId(), payment.id(), "payment.refunded",
                    PaymentEvents.json(payment.id(), "REFUNDED"), 5);
        }
    }

    private void revertToCaptured(PaymentRow payment, RefundResult.Decline decline) {
        transaction.executeWithoutResult(status -> repository.updateStatus(
                payment.id(), "REFUND_PENDING", "CAPTURED", payment.psp(), payment.pspRef()));

        meter.counter("payments.reconciled", "status", "REFUND_REJECTED").increment();
        log.warn("payment={} refund rejected by psp={} ({}); restored to CAPTURED",
                payment.id(), payment.psp(), decline.reason());
    }
}
