package io.payments.orchestrator.audit;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ReconciliationAuditRepository {

    private static final RowMapper<AuditRun> RUN_MAPPER = (rs, rowNum) -> new AuditRun(
            rs.getObject("id", UUID.class),
            instant(rs, "started_at"),
            instant(rs, "completed_at"),
            AuditStatus.valueOf(rs.getString("status")),
            rs.getInt("psp_count"),
            rs.getInt("payment_count"),
            rs.getInt("settlement_count"),
            rs.getInt("discrepancy_count"),
            rs.getString("detail"));

    private static final RowMapper<AuditDiscrepancy> DISCREPANCY_MAPPER = (rs, rowNum) -> new AuditDiscrepancy(
            rs.getObject("id", UUID.class),
            rs.getObject("run_id", UUID.class),
            rs.getString("psp"),
            rs.getObject("payment_id", UUID.class),
            DiscrepancyType.valueOf(rs.getString("type")),
            nullableLong(rs, "local_amount_minor"),
            nullableLong(rs, "settlement_amount_minor"),
            rs.getString("detail"),
            instant(rs, "created_at"));

    private final JdbcTemplate jdbc;

    public ReconciliationAuditRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID startRun(Instant startedAt, int pspCount) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                        INSERT INTO reconciliation_audit_runs
                            (id, started_at, status, psp_count)
                        VALUES (?, ?, 'RUNNING', ?)
                        """,
                id, Timestamp.from(startedAt), pspCount);
        return id;
    }

    public void completeRun(
            UUID runId,
            AuditStatus status,
            int paymentCount,
            int settlementCount,
            int discrepancyCount,
            String detail) {
        jdbc.update("""
                        UPDATE reconciliation_audit_runs
                        SET completed_at = now(),
                            status = ?,
                            payment_count = ?,
                            settlement_count = ?,
                            discrepancy_count = ?,
                            detail = ?
                        WHERE id = ?
                        """,
                status.name(), paymentCount, settlementCount, discrepancyCount, detail, runId);
    }

    public void insertFindings(UUID runId, List<AuditFinding> findings) {
        for (AuditFinding finding : findings) {
            jdbc.update("""
                            INSERT INTO reconciliation_discrepancies
                                (id, run_id, psp, payment_id, type, local_amount_minor,
                                 settlement_amount_minor, detail)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                    UUID.randomUUID(),
                    runId,
                    finding.psp(),
                    finding.paymentId(),
                    finding.type().name(),
                    finding.localAmountMinor(),
                    finding.settlementAmountMinor(),
                    finding.detail());
        }
    }

    public Optional<AuditRun> findLatestRun() {
        return jdbc.query("""
                        SELECT * FROM reconciliation_audit_runs
                        ORDER BY started_at DESC
                        LIMIT 1
                        """,
                RUN_MAPPER).stream().findFirst();
    }

    public Optional<AuditRun> findRun(UUID runId) {
        return jdbc.query("SELECT * FROM reconciliation_audit_runs WHERE id = ?", RUN_MAPPER, runId)
                .stream().findFirst();
    }

    public List<AuditDiscrepancy> findDiscrepancies(UUID runId) {
        return jdbc.query("""
                        SELECT * FROM reconciliation_discrepancies
                        WHERE run_id = ?
                        ORDER BY created_at, id
                        """,
                DISCREPANCY_MAPPER, runId);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp timestamp = rs.getTimestamp(column);
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
