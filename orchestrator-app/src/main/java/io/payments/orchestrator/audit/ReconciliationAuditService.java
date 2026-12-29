package io.payments.orchestrator.audit;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.payments.orchestrator.cluster.ClusterLock;
import io.payments.orchestrator.config.AppProperties;
import io.payments.orchestrator.persistence.AuditPaymentRow;
import io.payments.orchestrator.persistence.PaymentRepository;
import io.payments.orchestrator.psp.PspGateway;
import io.payments.orchestrator.psp.PspSettlements;
import io.payments.orchestrator.psp.SettlementRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Periodic settlement audit. Compares the local capture/refund ledger against
 * each PSP's settlement feed and persists a report of every mismatch.
 */
@Service
public class ReconciliationAuditService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationAuditService.class);

    private final PaymentRepository payments;
    private final ReconciliationAuditRepository repository;
    private final PspGateway gateway;
    private final AppProperties properties;
    private final MeterRegistry meter;
    private final ClusterLock clusterLock;
    private final AtomicInteger lastDiscrepancyCount = new AtomicInteger(-1);
    private final AtomicInteger lastStatusCode = new AtomicInteger(-1);

    public ReconciliationAuditService(
            PaymentRepository payments,
            ReconciliationAuditRepository repository,
            PspGateway gateway,
            AppProperties properties,
            MeterRegistry meter,
            ClusterLock clusterLock) {
        this.payments = payments;
        this.repository = repository;
        this.gateway = gateway;
        this.properties = properties;
        this.meter = meter;
        this.clusterLock = clusterLock;

        Gauge.builder("reconciliation.audit.last.discrepancies", lastDiscrepancyCount, AtomicInteger::get)
                .description("Discrepancies found by the most recent settlement audit")
                .register(meter);
        Gauge.builder("reconciliation.audit.last.status", lastStatusCode, AtomicInteger::get)
                .description("0=PASSED, 1=DISCREPANCIES, 2=PARTIAL, 3=FAILED, 4=RUNNING")
                .register(meter);
    }

    @Scheduled(fixedDelayString = "${app.audit.interval-ms:300000}")
    public void scheduled() {
        if (!properties.audit().enabled()) {
            return;
        }
        try {
            tryRunOnce();
        } catch (RuntimeException e) {
            log.error("scheduled reconciliation audit failed", e);
        }
    }

    /** Run only if this instance wins the cluster-wide audit lock and lease. */
    public Optional<AuditReport> tryRunOnce() {
        AtomicReference<AuditReport> result = new AtomicReference<>();
        boolean ran = clusterLock.tryRun(ClusterLock.AUDIT,
                properties.audit().intervalMs(), () -> result.set(runOnce()));
        return ran ? Optional.ofNullable(result.get()) : Optional.empty();
    }

    /**
     * Run an audit on demand. The advisory lock still prevents overlapping
     * audits, but the scheduled lease is ignored so an admin request is not
     * blocked for the rest of the interval.
     */
    public Optional<AuditReport> runNow() {
        AtomicReference<AuditReport> result = new AtomicReference<>();
        boolean ran = clusterLock.tryRun(ClusterLock.AUDIT, 0, () -> result.set(runOnce()));
        return ran ? Optional.ofNullable(result.get()) : Optional.empty();
    }

    public synchronized AuditReport runOnce() {
        List<String> psps = properties.psp().names();
        UUID runId = repository.startRun(Instant.now(), psps.size());
        List<AuditPaymentRow> localPayments = List.of();
        List<AuditFinding> findings = new ArrayList<>();
        Map<UUID, SettlementRecord> settlementsByPayment = new HashMap<>();
        Set<String> availablePsps = new HashSet<>();
        int settlementCount = 0;

        try {
            localPayments = payments.findAuditSnapshot();
            Map<UUID, AuditPaymentRow> localById = localPayments.stream()
                    .collect(Collectors.toMap(AuditPaymentRow::id, Function.identity()));

            for (String psp : psps) {
                PspSettlements snapshot = gateway.settlements(psp);
                if (snapshot instanceof PspSettlements.Available available) {
                    availablePsps.add(psp);
                    for (SettlementRecord record : available.records()) {
                        settlementCount++;
                        SettlementRecord previous = settlementsByPayment.putIfAbsent(record.paymentId(), record);
                        if (previous != null) {
                            findings.add(new AuditFinding(
                                    psp, record.paymentId(), DiscrepancyType.DUPLICATE_SETTLEMENT,
                                    record.amountMinor(), previous.amountMinor(),
                                    "payment appears in settlements for " + previous.psp() + " and " + psp));
                            continue;
                        }
                        compare(record, localById.get(record.paymentId()), findings);
                    }
                } else if (snapshot instanceof PspSettlements.Unavailable unavailable) {
                    findings.add(new AuditFinding(
                            psp, null, DiscrepancyType.PSP_UNAVAILABLE,
                            null, null, unavailable.detail()));
                }
            }

            addLocalFindings(localPayments, availablePsps, settlementsByPayment, findings);

            AuditStatus status = status(psps, availablePsps, findings);
            String detail = detail(status, psps, availablePsps, localPayments.size(), settlementCount, findings.size());
            repository.insertFindings(runId, findings);
            repository.completeRun(
                    runId, status, localPayments.size(), settlementCount, findings.size(), detail);
            recordMetrics(findings, status);

            log.info("reconciliation audit run={} status={} payments={} settlements={} discrepancies={}",
                    runId, status, localPayments.size(), settlementCount, findings.size());
            return report(runId);
        } catch (RuntimeException e) {
            repository.completeRun(
                    runId, AuditStatus.FAILED, localPayments.size(), settlementCount, findings.size(),
                    "audit failed: " + e.getMessage());
            recordMetrics(findings, AuditStatus.FAILED);
            log.error("reconciliation audit run={} failed", runId, e);
            throw e;
        }
    }

    private void compare(SettlementRecord settlement, AuditPaymentRow local, List<AuditFinding> findings) {
        if (local == null) {
            findings.add(new AuditFinding(
                    settlement.psp(), settlement.paymentId(), DiscrepancyType.MISSING_LOCALLY,
                    null, settlement.amountMinor(), "PSP settlement has no local payment"));
            return;
        }
        if (local.capturedMinor() <= 0) {
            findings.add(new AuditFinding(
                    settlement.psp(), local.id(), DiscrepancyType.LOCAL_NOT_CAPTURED,
                    local.amountMinor(), settlement.amountMinor(),
                    "local status=" + local.status() + " has no capture ledger"));
            return;
        }
        if (!settlement.psp().equals(local.psp())) {
            findings.add(new AuditFinding(
                    settlement.psp(), local.id(), DiscrepancyType.PSP_MISMATCH,
                    local.capturedMinor(), settlement.amountMinor(),
                    "local psp=" + local.psp() + " settlement psp=" + settlement.psp()));
        }
        if (local.capturedMinor() != settlement.amountMinor()) {
            findings.add(new AuditFinding(
                    settlement.psp(), local.id(), DiscrepancyType.AMOUNT_MISMATCH,
                    local.capturedMinor(), settlement.amountMinor(),
                    "local capture amount differs from PSP settlement amount"));
        }

        boolean localRefunded = local.refundedMinor() > 0 || "REFUNDED".equals(local.status());
        if (localRefunded && !settlement.refunded()) {
            findings.add(new AuditFinding(
                    settlement.psp(), local.id(), DiscrepancyType.REFUND_MISSING_AT_PSP,
                    local.refundedMinor(), null, "local refund has no PSP refund"));
        }
        if (settlement.refunded() && !localRefunded) {
            findings.add(new AuditFinding(
                    settlement.psp(), local.id(), DiscrepancyType.REFUND_MISSING_LOCALLY,
                    local.refundedMinor(), settlement.amountMinor(),
                    "PSP refund has no local refund ledger"));
        }
        if (settlement.refunded() && localRefunded && local.refundedMinor() != settlement.amountMinor()) {
            findings.add(new AuditFinding(
                    settlement.psp(), local.id(), DiscrepancyType.REFUND_AMOUNT_MISMATCH,
                    local.refundedMinor(), settlement.amountMinor(),
                    "local refund amount differs from PSP refund amount"));
        }
    }

    private void addLocalFindings(
            List<AuditPaymentRow> localPayments,
            Set<String> availablePsps,
            Map<UUID, SettlementRecord> settlementsByPayment,
            List<AuditFinding> findings) {

        for (AuditPaymentRow payment : localPayments) {
            boolean capturedStatus = "CAPTURED".equals(payment.status()) || "REFUNDED".equals(payment.status());
            if (capturedStatus && payment.capturedMinor() <= 0) {
                findings.add(new AuditFinding(
                        payment.psp(), payment.id(), DiscrepancyType.CAPTURE_LEDGER_MISSING,
                        payment.amountMinor(), null,
                        "local status=" + payment.status() + " has no capture ledger"));
            }
            if ("REFUNDED".equals(payment.status()) && payment.refundedMinor() <= 0) {
                findings.add(new AuditFinding(
                        payment.psp(), payment.id(), DiscrepancyType.REFUND_LEDGER_MISSING,
                        null, null, "local status=REFUNDED has no refund ledger"));
            }
            if (payment.netMinor() != 0) {
                findings.add(new AuditFinding(
                        payment.psp(), payment.id(), DiscrepancyType.LEDGER_UNBALANCED,
                        payment.netMinor(), null, "local ledger net is not zero"));
            }
            if (payment.capturedMinor() > 0
                    && payment.psp() != null
                    && availablePsps.contains(payment.psp())
                    && !settlementsByPayment.containsKey(payment.id())) {
                findings.add(new AuditFinding(
                        payment.psp(), payment.id(), DiscrepancyType.MISSING_AT_PSP,
                        payment.capturedMinor(), null,
                        "local status=" + payment.status() + " has no PSP settlement"));
            }
        }
    }

    private static AuditStatus status(List<String> psps, Set<String> availablePsps, List<AuditFinding> findings) {
        if (psps.isEmpty() || availablePsps.isEmpty()) {
            return AuditStatus.FAILED;
        }
        if (findings.isEmpty()) {
            return AuditStatus.PASSED;
        }
        boolean unavailable = findings.stream()
                .anyMatch(finding -> finding.type() == DiscrepancyType.PSP_UNAVAILABLE);
        return unavailable ? AuditStatus.PARTIAL : AuditStatus.DISCREPANCIES;
    }

    private static String detail(
            AuditStatus status,
            List<String> psps,
            Set<String> availablePsps,
            int paymentCount,
            int settlementCount,
            int discrepancyCount) {
        String detail = "%d PSP(s), %d payment(s), %d settlement(s), %d discrepancy(ies)"
                .formatted(psps.size(), paymentCount, settlementCount, discrepancyCount);
        if (status == AuditStatus.FAILED) {
            return detail + "; no PSP settlement feed available";
        }
        if (status == AuditStatus.PARTIAL) {
            return detail + "; partial coverage (" + availablePsps.size() + "/" + psps.size() + " PSPs available)";
        }
        return detail;
    }

    private void recordMetrics(List<AuditFinding> findings, AuditStatus status) {
        for (AuditFinding finding : findings) {
            meter.counter("reconciliation.audit.discrepancies", "type", finding.type().name()).increment();
        }
        lastDiscrepancyCount.set(findings.size());
        lastStatusCode.set(statusCode(status));
    }

    private static int statusCode(AuditStatus status) {
        return switch (status) {
            case PASSED -> 0;
            case DISCREPANCIES -> 1;
            case PARTIAL -> 2;
            case FAILED -> 3;
            case RUNNING -> 4;
        };
    }

    private AuditReport report(UUID runId) {
        AuditRun run = repository.findRun(runId)
                .orElseThrow(() -> new IllegalStateException("Audit run disappeared: " + runId));
        return new AuditReport(run, repository.findDiscrepancies(runId));
    }
}
