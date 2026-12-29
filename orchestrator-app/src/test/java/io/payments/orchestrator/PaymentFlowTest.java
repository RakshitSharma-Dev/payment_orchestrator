package io.payments.orchestrator;

import io.payments.core.FailureReason;
import io.payments.orchestrator.api.CreatePaymentRequest;
import io.payments.orchestrator.api.PaymentResponse;
import io.payments.orchestrator.psp.AuthorizeRequest;
import io.payments.orchestrator.psp.PspGateway;
import io.payments.orchestrator.psp.PspResult;
import io.payments.orchestrator.psp.PspStatus;
import io.payments.orchestrator.psp.RefundResult;
import io.payments.orchestrator.psp.RefundStatus;
import io.payments.orchestrator.service.CreateResult;
import io.payments.orchestrator.service.IdempotencyConflictException;
import io.payments.orchestrator.service.PaymentService;
import io.payments.orchestrator.service.ReconciliationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.hikari.maximum-pool-size=20",
        "app.reconciliation.enabled=false",
        "app.audit.enabled=false"})
@Testcontainers(disabledWithoutDocker = true)
class PaymentFlowTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    PaymentService payments;

    @Autowired
    ReconciliationService reconciliation;

    @Autowired
    JdbcTemplate jdbc;

    @MockBean
    PspGateway gateway;

    @BeforeEach
    void cleanDatabase() {
        jdbc.execute("TRUNCATE payments CASCADE");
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
                return payments.create("merchant-a", "idem-concurrent",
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
        Long paymentCount = jdbc.queryForObject(
                "SELECT count(*) FROM payments WHERE merchant_id = ? AND idempotency_key = ?",
                Long.class, "merchant-a", "idem-concurrent");
        Long ledgerCount = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, paymentId);
        Long net = jdbc.queryForObject("""
                SELECT sum(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END)
                FROM ledger_entries WHERE payment_id = ?
                """, Long.class, paymentId);

        assertThat(paymentCount).isEqualTo(1L);
        assertThat(ledgerCount).isEqualTo(2L);
        assertThat(net).isZero();
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref"));

        payments.create("merchant-a", "idem-conflict",
                new CreatePaymentRequest(1000, "INR", "tok_visa", "merchant-a"));

        assertThatThrownBy(() -> payments.create("merchant-a", "idem-conflict",
                new CreatePaymentRequest(2000, "INR", "tok_visa", "merchant-a")))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void timeoutWithChargedStatusProducesOneChargeAndNoFailover() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Timeout("read timed out"));
        when(gateway.status(anyString(), any(UUID.class)))
                .thenReturn(new PspStatus.Charged("psp_ref_timeout"));

        CreateResult result = payments.create("merchant-a", "idem-timeout",
                new CreatePaymentRequest(2500, "INR", "tok_visa", "merchant-a"));

        PaymentResponse payment = result.payment();
        assertThat(payment.status()).isEqualTo("CAPTURED");
        assertThat(payment.attempts()).hasSize(1);
        assertThat(payment.attempts().get(0).errorClass()).isEqualTo("TIMEOUT_RECOVERED");

        verify(gateway, times(1)).authorize(anyString(), any(AuthorizeRequest.class));
        verify(gateway, times(1)).status(anyString(), any(UUID.class));

        Long ledgerCount = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, payment.id());
        assertThat(ledgerCount).isEqualTo(2L);
    }

    @Test
    void hardDeclineCreatesNoLedgerEntries() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Decline(FailureReason.HARD_DECLINE, "insufficient funds"));

        CreateResult result = payments.create("merchant-a", "idem-hard",
                new CreatePaymentRequest(1500, "INR", "hard_tok", "merchant-a"));

        assertThat(result.payment().status()).isEqualTo("FAILED");
        assertThat(result.payment().attempts()).hasSize(1);

        Long ledgerCount = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, result.payment().id());
        assertThat(ledgerCount).isZero();
    }

    @Test
    void refundReversesLedgerAndEveryPaymentStillBalances() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_refund"));
        when(gateway.refund(anyString(), any(UUID.class), anyLong(), anyString(), anyString()))
                .thenReturn(new RefundResult.Success("refund_ref"));

        CreateResult created = payments.create("merchant-a", "idem-refund",
                new CreatePaymentRequest(3000, "INR", "tok_visa", "merchant-a"));
        PaymentResponse refunded = payments.refund(created.payment().id(), "merchant-a");

        assertThat(refunded.status()).isEqualTo("REFUNDED");

        Long ledgerCount = jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, created.payment().id());
        Long unbalanced = jdbc.queryForObject("""
                SELECT count(*) FROM (
                    SELECT payment_id
                    FROM ledger_entries
                    GROUP BY payment_id
                    HAVING sum(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END) <> 0
                ) unbalanced
                """, Long.class);

        assertThat(ledgerCount).isEqualTo(4L);
        assertThat(unbalanced).isZero();
    }

    @Test
    void ambiguousTimeoutParksPaymentThenReconciliationCapturesIt() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Timeout("read timed out"));
        when(gateway.status(anyString(), any(UUID.class)))
                .thenReturn(new PspStatus.Unknown("status endpoint down"));

        CreateResult created = payments.create("merchant-a", "idem-pending",
                new CreatePaymentRequest(1800, "INR", "tok_visa", "merchant-a"));

        UUID id = created.payment().id();
        assertThat(created.payment().status()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id)).isZero();

        when(gateway.status(anyString(), any(UUID.class)))
                .thenReturn(new PspStatus.Charged("psp_ref_reconciled"));
        backdate(id);
        reconciliation.reconcilePendingPayments();

        PaymentResponse reconciled = payments.get(id, "merchant-a");
        assertThat(reconciled.status()).isEqualTo("CAPTURED");
        assertThat(reconciled.pspRef()).isEqualTo("psp_ref_reconciled");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id)).isEqualTo(2L);
    }

    @Test
    void ambiguousRefundParksPaymentThenReconciliationRefundsIt() {
        when(gateway.authorize(anyString(), any(AuthorizeRequest.class)))
                .thenReturn(new PspResult.Success("psp_ref_refund_pending"));
        when(gateway.refund(anyString(), any(UUID.class), anyLong(), anyString(), anyString()))
                .thenReturn(new RefundResult.Timeout("refund read timed out"));

        CreateResult created = payments.create("merchant-a", "idem-refund-pending",
                new CreatePaymentRequest(2200, "INR", "tok_visa", "merchant-a"));
        UUID id = created.payment().id();

        PaymentResponse pending = payments.refund(id, "merchant-a");
        assertThat(pending.status()).isEqualTo("REFUND_PENDING");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id)).isEqualTo(2L);

        when(gateway.refundStatus(anyString(), any(UUID.class)))
                .thenReturn(new RefundStatus.Refunded("refund_ref_reconciled"));
        backdate(id);
        reconciliation.reconcilePendingRefunds();

        PaymentResponse refunded = payments.get(id, "merchant-a");
        assertThat(refunded.status()).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE payment_id = ?", Long.class, id)).isEqualTo(4L);
    }

    private void backdate(UUID id) {
        jdbc.update("UPDATE payments SET updated_at = now() - interval '1 minute' WHERE id = ?", id);
    }
}
