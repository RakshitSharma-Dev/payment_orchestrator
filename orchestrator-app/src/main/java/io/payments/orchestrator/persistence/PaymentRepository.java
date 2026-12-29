package io.payments.orchestrator.persistence;

import io.payments.core.ledger.LedgerEntry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PaymentRepository {

    private static final RowMapper<PaymentRow> PAYMENT_MAPPER = (rs, rowNum) -> new PaymentRow(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            rs.getLong("amount_minor"),
            rs.getString("currency"),
            rs.getString("method_token"),
            rs.getString("status"),
            rs.getString("psp"),
            rs.getString("psp_ref"),
            rs.getString("idempotency_key"),
            rs.getString("request_hash"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"));

    private static final RowMapper<AuditPaymentRow> AUDIT_PAYMENT_MAPPER = (rs, rowNum) -> new AuditPaymentRow(
            rs.getObject("id", UUID.class),
            rs.getString("merchant_id"),
            rs.getString("status"),
            rs.getString("psp"),
            rs.getString("psp_ref"),
            rs.getLong("amount_minor"),
            rs.getLong("captured_minor"),
            rs.getLong("refunded_minor"),
            rs.getLong("net_minor"));

    private static final RowMapper<AttemptRow> ATTEMPT_MAPPER = (rs, rowNum) -> new AttemptRow(
            rs.getObject("id", UUID.class),
            rs.getObject("payment_id", UUID.class),
            rs.getString("psp"),
            rs.getString("outcome"),
            rs.getString("error_class"),
            rs.getInt("latency_ms"),
            instant(rs, "created_at"));

    private final JdbcTemplate jdbc;

    public PaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The unique constraint on (merchant_id, idempotency_key) is the idempotency guard.
     * Exactly one concurrent caller gets the id back; everyone else gets empty.
     */
    public UUID insertIfAbsent(
            UUID id,
            String merchantId,
            long amountMinor,
            String currency,
            String methodToken,
            String idempotencyKey,
            String requestHash) {

        String sql = """
                INSERT INTO payments
                    (id, merchant_id, amount_minor, currency, method_token, status,
                     idempotency_key, request_hash, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, 'CREATED', ?, ?, now(), now())
                ON CONFLICT (merchant_id, idempotency_key) DO NOTHING
                RETURNING id
                """;

        List<UUID> ids = jdbc.query(sql,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                id, merchantId, amountMinor, currency, methodToken, idempotencyKey, requestHash);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public Optional<PaymentRow> findById(UUID id) {
        return jdbc.query("SELECT * FROM payments WHERE id = ?", PAYMENT_MAPPER, id)
                .stream().findFirst();
    }

    public Optional<PaymentRow> findByMerchantAndIdempotencyKey(String merchantId, String idempotencyKey) {
        return jdbc.query(
                        "SELECT * FROM payments WHERE merchant_id = ? AND idempotency_key = ?",
                        PAYMENT_MAPPER, merchantId, idempotencyKey)
                .stream().findFirst();
    }

    /**
     * Payments parked in an ambiguous state and old enough to reconcile.
     */
    public List<PaymentRow> findReconcilable(String status, Instant updatedBefore, int limit) {
        return jdbc.query("""
                        SELECT * FROM payments
                        WHERE status = ? AND updated_at < ?
                        ORDER BY updated_at ASC
                        LIMIT ?
                        """,
                PAYMENT_MAPPER, status, Timestamp.from(updatedBefore), limit);
    }

    public long countByStatus(String status) {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM payments WHERE status = ?", Long.class, status);
        return count == null ? 0 : count;
    }

    public List<AuditPaymentRow> findAuditSnapshot() {
        return jdbc.query("""
                        SELECT p.id,
                               p.merchant_id,
                               p.status,
                               p.psp,
                               p.psp_ref,
                               p.amount_minor,
                               coalesce(sum(CASE
                                   WHEN l.entry_kind = 'CAPTURE' AND l.direction = 'DEBIT'
                                   THEN l.amount_minor ELSE 0 END), 0) AS captured_minor,
                               coalesce(sum(CASE
                                   WHEN l.entry_kind = 'REFUND' AND l.direction = 'CREDIT'
                                   THEN l.amount_minor ELSE 0 END), 0) AS refunded_minor,
                               coalesce(sum(CASE
                                   WHEN l.direction = 'DEBIT' THEN l.amount_minor
                                   ELSE -l.amount_minor END), 0) AS net_minor
                        FROM payments p
                        LEFT JOIN ledger_entries l ON l.payment_id = p.id
                        GROUP BY p.id, p.merchant_id, p.status, p.psp, p.psp_ref, p.amount_minor
                        ORDER BY p.id
                        """,
                AUDIT_PAYMENT_MAPPER);
    }

    public List<AttemptRow> findAttempts(UUID paymentId) {
        return jdbc.query(
                "SELECT * FROM payment_attempts WHERE payment_id = ? ORDER BY created_at ASC",
                ATTEMPT_MAPPER, paymentId);
    }

    public int updateStatus(UUID id, String expectedStatus, String newStatus, String psp, String pspRef) {
        return jdbc.update("""
                        UPDATE payments
                        SET status = ?, psp = ?, psp_ref = ?, updated_at = now()
                        WHERE id = ? AND status = ?
                        """,
                newStatus, psp, pspRef, id, expectedStatus);
    }

    public void insertAttempt(UUID paymentId, String psp, String outcome, String errorClass, long latencyMs) {
        jdbc.update("""
                        INSERT INTO payment_attempts
                            (id, payment_id, psp, outcome, error_class, latency_ms, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, now())
                        """,
                UUID.randomUUID(), paymentId, psp, outcome, errorClass, latencyMs);
    }

    public void insertLedger(List<LedgerEntry> entries) {
        for (LedgerEntry entry : entries) {
            jdbc.update("""
                            INSERT INTO ledger_entries
                                (id, payment_id, account, direction, amount_minor, entry_kind, created_at)
                            VALUES (?, ?, ?, ?, ?, ?, now())
                            """,
                    UUID.randomUUID(),
                    entry.paymentId(),
                    entry.account(),
                    entry.direction().name(),
                    entry.amountMinor(),
                    entry.kind().name());
        }
    }

    /**
     * Sliding window stats: last N attempts per PSP within the window.
     * Hard declines are excluded from the denominator: they are customer failures,
     * not PSP health signals.
     */
    public Map<String, PspStatRow> loadPspStats(int windowSeconds, int maxAttemptsPerPsp) {
        String sql = """
                SELECT psp,
                       count(*) FILTER (WHERE error_class IS DISTINCT FROM 'HARD_DECLINE') AS attempts,
                       count(*) FILTER (WHERE outcome = 'SUCCESS') AS successes,
                       coalesce(percentile_cont(0.95) WITHIN GROUP (ORDER BY latency_ms), 0) AS p95
                FROM (
                    SELECT psp, outcome, error_class, latency_ms, created_at,
                           row_number() OVER (PARTITION BY psp ORDER BY created_at DESC) AS rn
                    FROM payment_attempts
                    WHERE created_at >= now() - (? * interval '1 second')
                ) recent
                WHERE rn <= ?
                GROUP BY psp
                """;

        Map<String, PspStatRow> result = new HashMap<>();
        jdbc.query(sql, (RowCallbackHandler) rs -> result.put(rs.getString("psp"), new PspStatRow(
                rs.getString("psp"),
                rs.getLong("attempts"),
                rs.getLong("successes"),
                rs.getDouble("p95"))), windowSeconds, maxAttemptsPerPsp);
        return result;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }
}
