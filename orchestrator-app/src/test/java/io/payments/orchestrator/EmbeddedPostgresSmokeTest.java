package io.payments.orchestrator;

import io.payments.core.FailureReason;
import io.payments.orchestrator.api.CreatePaymentRequest;
import io.payments.orchestrator.audit.AuditDiscrepancy;
import io.payments.orchestrator.audit.AuditReport;
import io.payments.orchestrator.audit.AuditStatus;
import io.payments.orchestrator.audit.DiscrepancyType;
import io.payments.orchestrator.audit.ReconciliationAuditService;
import io.payments.orchestrator.cluster.ClusterLock;
import io.payments.orchestrator.psp.AuthorizeRequest;
import io.payments.orchestrator.psp.PspGateway;
import io.payments.orchestrator.psp.PspResult;
import io.payments.orchestrator.psp.PspSettlements;
import io.payments.orchestrator.psp.PspStatus;
import io.payments.orchestrator.psp.RefundResult;
import io.payments.orchestrator.psp.RefundStatus;
import io.payments.orchestrator.psp.SettlementRecord;
import io.payments.orchestrator.service.CreateResult;
import io.payments.orchestrator.service.PaymentService;
import io.payments.orchestrator.service.ReconciliationService;
import io.payments.orchestrator.service.RouterService;
import io.payments.orchestrator.webhook.WebhookRepository;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "app.reconciliation.enabled=false",
        "app.anomaly.enabled=false",
        "app.audit.enabled=false",
        "app.webhook.dispatch-interval-ms=3600000"
})
class EmbeddedPostgresSmokeTest {

    static EmbeddedPostgres postgres;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        try {
            postgres = EmbeddedPostgres.builder().start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "postgres");
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "10");
    }

    @AfterAll
    static void stop() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    @Autowired
    PaymentService payments;

    @Autowired
    ReconciliationService reconciliation;

    @Autowired
    WebhookRepository webhookRepository;

    @Autowired
    ReconciliationAuditService audit;

    @Autowired
    ClusterLock clusterLock;

    @Autowired
    RouterService router;

    @Autowired
    JdbcTemplate jdbc;

    @MockBean
    PspGateway gateway;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE payments, webhook_subscriptions, reconciliation_audit_runs, cluster_settings, cluster_tasks CASCADE");
    }

    @Test
    void oneHundredConcurrentDuplicatesProduceOnePaymentAndOneBalancedPair() throws Exception {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_concurrent"));

        int callers = 100;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<CreateResult>> futures = new ArrayList<>();

        for (int i = 0; i < callers; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                return payments.create("merchant-a", "smoke-concurrent",
                        new CreatePaymentRequest(1999, "INR", "tok_visa", "merchant-a"));
            }));
        }

        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
        start.countDown();

        Set<UUID> paymentIds = new HashSet<>();
        int createdCount = 0;
        for (Future<CreateResult> future : futures) {
            CreateResult result = future.get(30, TimeUnit.SECONDS);
            paymentIds.add(result.payment().id());
            if (result.created()) {
                createdCount++;
            }
        }
        pool.shutdownNow();

        assertThat(paymentIds).hasSize(1);
        assertThat(createdCount).isEqualTo(1);

        UUID paymentId = paymentIds.iterator().next();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM payments WHERE merchant_id = ? AND idempotency_key = ?",
                Long.class, "merchant-a", "smoke-concurrent")).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, paymentId)).isEqualTo(2L);
        assertThat(net(paymentId)).isZero();
    }

    @Test
    void captureTimeoutRecoveryAndRefundAgainstRealPostgres() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_smoke"));

        CreateResult created = payments.create("merchant-a", "smoke-1",
                new CreatePaymentRequest(1999, "INR", "tok_visa", "merchant-a"));

        assertThat(created.payment().status()).isEqualTo("CAPTURED");
        assertThat(created.payment().attempts()).hasSize(1);
        assertThat(created.payment().attempts().get(0).outcome()).isEqualTo("SUCCESS");

        UUID id = created.payment().id();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id))
                .isEqualTo(2L);
        assertThat(net(id)).isZero();

        when(gateway.refund(anyString(), any(UUID.class), anyLong(), anyString(), anyString()))
                .thenReturn(new RefundResult.Success("refund_ref_smoke"));
        payments.refund(id, "merchant-a");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id))
                .isEqualTo(4L);
        assertThat(net(id)).isZero();

        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Timeout("read timed out"));
        when(gateway.status(anyString(), any(UUID.class)))
                .thenReturn(new PspStatus.Charged("psp_ref_timeout"));

        CreateResult timeout = payments.create("merchant-a", "smoke-timeout",
                new CreatePaymentRequest(500, "INR", "timeout_demo", "merchant-a"));

        assertThat(timeout.payment().status()).isEqualTo("CAPTURED");
        assertThat(timeout.payment().attempts()).hasSize(1);
        assertThat(timeout.payment().attempts().get(0).errorClass()).isEqualTo("TIMEOUT_RECOVERED");
        verify(gateway, times(2)).authorize(anyString(), any(AuthorizeRequest.class));
        verify(gateway, times(1)).status(anyString(), any(UUID.class));

        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Decline(FailureReason.HARD_DECLINE, "no funds"));

        CreateResult hard = payments.create("merchant-a", "smoke-hard",
                new CreatePaymentRequest(700, "INR", "hard_tok", "merchant-a"));
        assertThat(hard.payment().status()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, hard.payment().id()))
                .isZero();
    }

    @Test
    void ambiguousOutcomesAreReconciledAgainstRealPostgres() {
        webhookRepository.insert(UUID.randomUUID(), "merchant-a", "https://example.test/ambiguous",
                "0123456789abcdef0123456789abcdef");

        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Timeout("read timed out"));
        when(gateway.status(anyString(), any(UUID.class)))
                .thenReturn(new PspStatus.Unknown("status endpoint down"));

        CreateResult created = payments.create("merchant-a", "smoke-pending",
                new CreatePaymentRequest(1800, "INR", "tok_visa", "merchant-a"));
        UUID id = created.payment().id();

        assertThat(created.payment().status()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id))
                .isZero();
        assertThat(webhookCount(id, "payment.captured")).isZero();

        when(gateway.status(anyString(), any(UUID.class)))
                .thenReturn(new PspStatus.Charged("psp_ref_reconciled"));
        backdate(id);
        reconciliation.reconcilePendingPayments();

        assertThat(payments.get(id, "merchant-a").status()).isEqualTo("CAPTURED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id))
                .isEqualTo(2L);
        assertThat(net(id)).isZero();
        assertThat(webhookCount(id, "payment.captured")).isEqualTo(1L);

        when(gateway.refund(anyString(), any(UUID.class), anyLong(), anyString(), anyString()))
                .thenReturn(new RefundResult.Timeout("refund read timed out"));
        assertThat(payments.refund(id, "merchant-a").status()).isEqualTo("REFUND_PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id))
                .isEqualTo(2L);
        assertThat(webhookCount(id, "payment.refunded")).isZero();

        when(gateway.refundStatus(anyString(), any(UUID.class)))
                .thenReturn(new RefundStatus.Refunded("refund_ref_reconciled"));
        backdate(id);
        reconciliation.reconcilePendingRefunds();

        assertThat(payments.get(id, "merchant-a").status()).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id))
                .isEqualTo(4L);
        assertThat(net(id)).isZero();
        assertThat(webhookCount(id, "payment.refunded")).isEqualTo(1L);
    }

    @Test
    void clusterLockElectsOneWorkerAndReleasesAfterTheTask() throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> holder = pool.submit(() -> clusterLock.tryRun("test-lock", () -> {
                locked.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

            AtomicBoolean secondRan = new AtomicBoolean();
            assertThat(clusterLock.tryRun("test-lock", () -> secondRan.set(true))).isFalse();
            assertThat(secondRan).isFalse();

            release.countDown();
            assertThat(holder.get(10, TimeUnit.SECONDS)).isTrue();

            AtomicBoolean thirdRan = new AtomicBoolean();
            assertThat(clusterLock.tryRun("test-lock", () -> thirdRan.set(true))).isTrue();
            assertThat(thirdRan).isTrue();

            AtomicBoolean leasedRun = new AtomicBoolean();
            assertThat(clusterLock.tryRun("test-lease", 60_000, () -> leasedRun.set(true))).isTrue();
            assertThat(leasedRun).isTrue();
            AtomicBoolean duplicateRun = new AtomicBoolean();
            assertThat(clusterLock.tryRun("test-lease", 60_000, () -> duplicateRun.set(true))).isFalse();
            assertThat(duplicateRun).isFalse();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void manualAuditIgnoresScheduledLease() {
        when(gateway.settlements(anyString()))
                .thenReturn(new PspSettlements.Unavailable("test", "not configured"));

        AtomicBoolean scheduledRan = new AtomicBoolean();
        assertThat(clusterLock.tryRun(ClusterLock.AUDIT, 60_000, () -> scheduledRan.set(true))).isTrue();
        assertThat(scheduledRan).isTrue();

        assertThat(audit.tryRunOnce()).isEmpty();
        assertThat(audit.runNow()).isPresent();
    }

    @Test
    void routingStrategyIsSharedThroughPostgres() {
        router.setStrategy("THOMPSON");

        assertThat(router.activeStrategy()).isEqualTo("THOMPSON");
        assertThat(jdbc.queryForObject(
                "SELECT value FROM cluster_settings WHERE key = 'routing.strategy'",
                String.class)).isEqualTo("THOMPSON");

        router.setStrategy("SUCCESS_RATE");
    }

    @Test
    void auditPassesWhenLedgerMatchesSettlementFeed() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_audit"));
        CreateResult created = payments.create("merchant-a", "audit-pass",
                new CreatePaymentRequest(1999, "INR", "tok_visa", "merchant-a"));
        UUID id = created.payment().id();
        String psp = created.payment().psp();
        stubSettlements(Map.of(psp, List.of(
                new SettlementRecord(psp, id, "psp_ref_audit", 1999, false, null))));

        AuditReport report = audit.runOnce();

        assertThat(report.run().status()).isEqualTo(AuditStatus.PASSED);
        assertThat(report.run().paymentCount()).isEqualTo(1);
        assertThat(report.run().settlementCount()).isEqualTo(1);
        assertThat(report.discrepancies()).isEmpty();
    }

    @Test
    void auditReportsAmountMismatchAndMissingSettlement() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_audit"));
        CreateResult first = payments.create("merchant-a", "audit-mismatch-1",
                new CreatePaymentRequest(1999, "INR", "tok_visa", "merchant-a"));
        CreateResult second = payments.create("merchant-a", "audit-mismatch-2",
                new CreatePaymentRequest(2500, "INR", "tok_visa", "merchant-a"));

        Map<String, List<SettlementRecord>> settlements = new HashMap<>();
        settlements.computeIfAbsent(first.payment().psp(), ignored -> new ArrayList<>())
                .add(new SettlementRecord(first.payment().psp(), first.payment().id(),
                        first.payment().pspRef(), 1000, false, null));
        stubSettlements(settlements);

        AuditReport report = audit.runOnce();

        assertThat(report.run().status()).isEqualTo(AuditStatus.DISCREPANCIES);
        assertThat(report.discrepancies())
                .extracting(AuditDiscrepancy::type)
                .contains(DiscrepancyType.AMOUNT_MISMATCH, DiscrepancyType.MISSING_AT_PSP);
        assertThat(report.discrepancies())
                .filteredOn(d -> d.paymentId().equals(second.payment().id()))
                .extracting(AuditDiscrepancy::type)
                .containsExactly(DiscrepancyType.MISSING_AT_PSP);
    }

    @Test
    void auditReportsRefundMismatches() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_audit"));
        when(gateway.refund(anyString(), any(UUID.class), anyLong(), anyString(), anyString()))
                .thenReturn(new RefundResult.Success("refund_ref_audit"));

        CreateResult refunded = payments.create("merchant-a", "audit-refunded",
                new CreatePaymentRequest(1800, "INR", "tok_visa", "merchant-a"));
        payments.refund(refunded.payment().id(), "merchant-a");
        CreateResult captured = payments.create("merchant-a", "audit-captured",
                new CreatePaymentRequest(2100, "INR", "tok_visa", "merchant-a"));

        Map<String, List<SettlementRecord>> settlements = new HashMap<>();
        settlements.computeIfAbsent(refunded.payment().psp(), ignored -> new ArrayList<>())
                .add(new SettlementRecord(refunded.payment().psp(), refunded.payment().id(),
                        refunded.payment().pspRef(), 1800, false, null));
        settlements.computeIfAbsent(captured.payment().psp(), ignored -> new ArrayList<>())
                .add(new SettlementRecord(captured.payment().psp(), captured.payment().id(),
                        captured.payment().pspRef(), 2100, true, "refund_ref_psp"));
        stubSettlements(settlements);

        AuditReport report = audit.runOnce();

        assertThat(report.run().status()).isEqualTo(AuditStatus.DISCREPANCIES);
        assertThat(report.discrepancies())
                .extracting(AuditDiscrepancy::type)
                .contains(DiscrepancyType.REFUND_MISSING_AT_PSP,
                        DiscrepancyType.REFUND_MISSING_LOCALLY);
    }

    @Test
    void auditReportsRefundAmountMismatch() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_audit"));
        when(gateway.refund(anyString(), any(UUID.class), anyLong(), anyString(), anyString()))
                .thenReturn(new RefundResult.Success("refund_ref_audit"));

        CreateResult refunded = payments.create("merchant-a", "audit-refund-amount",
                new CreatePaymentRequest(1800, "INR", "tok_visa", "merchant-a"));
        payments.refund(refunded.payment().id(), "merchant-a");
        stubSettlements(Map.of(refunded.payment().psp(), List.of(
                new SettlementRecord(refunded.payment().psp(), refunded.payment().id(),
                        refunded.payment().pspRef(), 1500, true, "refund_ref_psp"))));

        AuditReport report = audit.runOnce();

        assertThat(report.run().status()).isEqualTo(AuditStatus.DISCREPANCIES);
        assertThat(report.discrepancies())
                .extracting(AuditDiscrepancy::type)
                .contains(DiscrepancyType.AMOUNT_MISMATCH,
                        DiscrepancyType.REFUND_AMOUNT_MISMATCH);
    }

    @Test
    void auditIsPartialWhenOnePspSettlementFeedIsUnavailable() {
        when(gateway.settlements("psp-a"))
                .thenReturn(new PspSettlements.Available("psp-a", List.of()));
        when(gateway.settlements("psp-b"))
                .thenReturn(new PspSettlements.Unavailable("psp-b", "503"));
        when(gateway.settlements("psp-c"))
                .thenReturn(new PspSettlements.Unavailable("psp-c", "503"));

        AuditReport report = audit.runOnce();

        assertThat(report.run().status()).isEqualTo(AuditStatus.PARTIAL);
        assertThat(report.discrepancies())
                .extracting(AuditDiscrepancy::type)
                .containsOnly(DiscrepancyType.PSP_UNAVAILABLE);
        assertThat(report.discrepancies()).hasSize(2);
    }

    private void stubSettlements(Map<String, List<SettlementRecord>> byPsp) {
        when(gateway.settlements(anyString())).thenAnswer(invocation -> {
            String psp = invocation.getArgument(0);
            return new PspSettlements.Available(psp, byPsp.getOrDefault(psp, List.of()));
        });
    }

    private void backdate(UUID id) {
        jdbc.update("UPDATE payments SET updated_at = now() - interval '1 minute' WHERE id = ?", id);
    }

    private Long webhookCount(UUID paymentId, String eventType) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM webhook_deliveries
                WHERE payment_id = ? AND event_type = ?
                """, Long.class, paymentId, eventType);
    }

    private Long net(UUID paymentId) {
        return jdbc.queryForObject("""
                SELECT sum(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END)
                FROM ledger_entries WHERE payment_id = ?
                """, Long.class, paymentId);
    }
}
