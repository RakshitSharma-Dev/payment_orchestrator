package io.payments.orchestrator.webhook;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Persistence layer for webhook subscriptions and the delivery outbox.
 */
@Repository
public class WebhookRepository {

    private static final RowMapper<WebhookSubscription> SUB_MAPPER = (rs, n) ->
            new WebhookSubscription(
                    rs.getObject("id", UUID.class),
                    rs.getString("merchant_id"),
                    rs.getString("url"),
                    rs.getString("secret"),
                    rs.getBoolean("enabled"));

    private static final RowMapper<WebhookDelivery> DELIVERY_MAPPER = (rs, n) ->
            new WebhookDelivery(
                    rs.getObject("d_id", UUID.class),
                    rs.getObject("subscription_id", UUID.class),
                    rs.getObject("payment_id", UUID.class),
                    rs.getString("event_type"),
                    rs.getString("payload"),
                    rs.getString("url"),
                    rs.getString("secret"),
                    rs.getInt("attempts"),
                    rs.getInt("max_attempts"));

    private final JdbcTemplate jdbc;

    public WebhookRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ── subscriptions ────────────────────────────────────────────────────────

    public WebhookSubscription insert(UUID id, String merchantId, String url, String secret) {
        return jdbc.queryForObject("""
                        INSERT INTO webhook_subscriptions
                            (id, merchant_id, url, secret, created_at, updated_at)
                        VALUES (?, ?, ?, ?, now(), now())
                        ON CONFLICT (merchant_id, url) DO UPDATE
                            SET updated_at = now()
                        RETURNING *
                        """,
                SUB_MAPPER, id, merchantId, url, secret);
    }

    public WebhookSubscription findSubscription(UUID id) {
        return jdbc.queryForObject(
                "SELECT * FROM webhook_subscriptions WHERE id = ?", SUB_MAPPER, id);
    }

    public List<WebhookSubscription> findByMerchant(String merchantId) {
        return jdbc.query(
                "SELECT * FROM webhook_subscriptions WHERE merchant_id = ? AND enabled = true",
                SUB_MAPPER, merchantId);
    }

    public int enable(UUID id, boolean enabled) {
        return jdbc.update(
                "UPDATE webhook_subscriptions SET enabled = ?, updated_at = now() WHERE id = ?",
                enabled, id);
    }

    public int delete(UUID id) {
        return jdbc.update("DELETE FROM webhook_subscriptions WHERE id = ?", id);
    }

    // ── delivery outbox ──────────────────────────────────────────────────────

    public void enqueue(UUID deliveryId, UUID subscriptionId, UUID paymentId,
                        String eventType, String payload, int maxAttempts) {
        jdbc.update("""
                        INSERT INTO webhook_deliveries
                            (id, subscription_id, payment_id, event_type, payload,
                             max_attempts, next_attempt_at, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, now(), now(), now())
                        """,
                deliveryId, subscriptionId, paymentId, eventType, payload, maxAttempts);
    }

    /**
     * Fetch up to {@code limit} PENDING deliveries whose next_attempt_at is in the past.
     * Joins subscription to get url/secret in one query.
     */
    public List<WebhookDelivery> pollDue(int limit) {
        return jdbc.query("""
                        SELECT d.id AS d_id, d.subscription_id, d.payment_id,
                               d.event_type, d.payload, d.attempts, d.max_attempts,
                               s.url, s.secret
                        FROM webhook_deliveries d
                        JOIN webhook_subscriptions s ON s.id = d.subscription_id
                        WHERE d.status = 'PENDING'
                          AND d.next_attempt_at <= now()
                          AND s.enabled = true
                        ORDER BY d.next_attempt_at ASC
                        LIMIT ?
                        """,
                DELIVERY_MAPPER, limit);
    }

    public void markDelivered(UUID deliveryId, String lastResponse) {
        jdbc.update("""
                        UPDATE webhook_deliveries
                        SET status = 'DELIVERED', last_response = ?, updated_at = now()
                        WHERE id = ?
                        """,
                lastResponse, deliveryId);
    }

    /**
     * Increment attempt count, schedule the next retry with exponential back-off,
     * and mark FAILED when max_attempts is exhausted.
     */
    public void markFailed(UUID deliveryId, int attempts, int maxAttempts, String lastResponse) {
        boolean exhausted = attempts >= maxAttempts;
        // Exponential back-off: 30s, 60s, 2m, 4m, 8m …
        long nextDelaySeconds = Math.min(30L * (1L << (attempts - 1)), 3600L);
        Instant nextAttempt = Instant.now().plusSeconds(nextDelaySeconds);

        jdbc.update("""
                        UPDATE webhook_deliveries
                        SET attempts = ?, status = ?,
                            next_attempt_at = ?,
                            last_response = ?,
                            updated_at = now()
                        WHERE id = ?
                        """,
                attempts,
                exhausted ? "FAILED" : "PENDING",
                Timestamp.from(nextAttempt),
                lastResponse,
                deliveryId);
    }
}
