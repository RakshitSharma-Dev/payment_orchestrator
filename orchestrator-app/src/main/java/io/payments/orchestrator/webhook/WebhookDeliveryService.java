package io.payments.orchestrator.webhook;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.payments.orchestrator.cluster.ClusterLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Delivers webhook events to subscriber endpoints.
 *
 * <h2>Retry policy</h2>
 * <ul>
 *   <li>Up to {@code maxAttempts} attempts per delivery (default 5).</li>
 *   <li>Exponential back-off starting at 30 s, capped at 1 h.</li>
 *   <li>Any 2xx response is a success; everything else is a failure.</li>
 *   <li>HMAC-SHA256 signature in {@code X-Webhook-Signature} header so
 *       subscribers can verify the request is from us.</li>
 * </ul>
 */
@Service
public class WebhookDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryService.class);

    private static final int POLL_BATCH = 50;
    private static final int CONNECT_TIMEOUT_MS = 2_000;
    private static final int REQUEST_TIMEOUT_MS = 5_000;

    private final WebhookRepository repo;
    private final MeterRegistry meter;
    private final ClusterLock clusterLock;
    private final long dispatchIntervalMs;
    private final HttpClient http;

    public WebhookDeliveryService(
            WebhookRepository repo,
            MeterRegistry meter,
            ClusterLock clusterLock,
            @Value("${app.webhook.dispatch-interval-ms:5000}") long dispatchIntervalMs) {
        this.repo = repo;
        this.meter = meter;
        this.clusterLock = clusterLock;
        this.dispatchIntervalMs = dispatchIntervalMs;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(CONNECT_TIMEOUT_MS))
                .build();
    }

    // ── outbox publishing (called by PaymentService on state changes) ────────

    /**
     * Enqueue one event for each active subscription of the payment's merchant.
     *
     * @param merchantId  merchant that owns the payment
     * @param paymentId   payment ID
     * @param eventType   e.g. {@code payment.captured}
     * @param payload     JSON body to POST
     * @param maxAttempts max retries before the delivery is marked FAILED
     */
    public void publish(String merchantId, UUID paymentId,
                        String eventType, String payload, int maxAttempts) {
        List<WebhookSubscription> subs = repo.findByMerchant(merchantId);
        for (WebhookSubscription sub : subs) {
            repo.enqueue(UUID.randomUUID(), sub.id(), paymentId, eventType, payload, maxAttempts);
        }
        if (!subs.isEmpty()) {
            log.debug("enqueued event={} for payment={} to {} subscriber(s)", eventType, paymentId, subs.size());
        }
    }

    // ── background delivery loop ──────────────────────────────────────────────

    @Scheduled(fixedDelayString = "${app.webhook.dispatch-interval-ms:5000}")
    public void dispatch() {
        clusterLock.tryRun(ClusterLock.WEBHOOK_DISPATCH, dispatchIntervalMs, this::dispatchOnce);
    }

    private void dispatchOnce() {
        List<WebhookDelivery> due = repo.pollDue(POLL_BATCH);
        for (WebhookDelivery delivery : due) {
            try {
                deliver(delivery);
            } catch (RuntimeException e) {
                log.error("webhook dispatch failed delivery={}", delivery.deliveryId(), e);
            }
        }
    }

    // ── internal ─────────────────────────────────────────────────────────────

    private void deliver(WebhookDelivery delivery) {
        int attempt = delivery.attempts() + 1;

        String signature;
        try {
            signature = sign(delivery.payload(), delivery.secret());
        } catch (RuntimeException e) {
            // A bad stored secret must not poison the whole delivery loop.
            String reason = "bad-secret: " + e.getMessage();
            log.error("webhook signing failed delivery={} reason={}", delivery.deliveryId(), reason);
            repo.markFailed(delivery.deliveryId(), attempt, delivery.maxAttempts(), reason);
            return;
        }

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder()
                    .uri(URI.create(delivery.url()))
                    .timeout(Duration.ofMillis(REQUEST_TIMEOUT_MS))
                    .header("Content-Type", "application/json")
                    .header("X-Webhook-Event", delivery.eventType())
                    .header("X-Webhook-Delivery", delivery.deliveryId().toString())
                    .header("X-Webhook-Signature", "sha256=" + signature)
                    .POST(HttpRequest.BodyPublishers.ofString(delivery.payload(), StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException e) {
            log.error("bad webhook URL delivery={} url={}", delivery.deliveryId(), delivery.url(), e);
            repo.markFailed(delivery.deliveryId(), attempt, delivery.maxAttempts(), "bad-url: " + e.getMessage());
            return;
        }

        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            String status = String.valueOf(response.statusCode());

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                repo.markDelivered(delivery.deliveryId(), status);
                counter("webhook.delivered", delivery.eventType()).increment();
                log.debug("webhook delivered delivery={} status={}", delivery.deliveryId(), status);
            } else {
                log.warn("webhook rejected delivery={} attempt={}/{} status={}",
                        delivery.deliveryId(), attempt, delivery.maxAttempts(), status);
                repo.markFailed(delivery.deliveryId(), attempt, delivery.maxAttempts(), "http-" + status);
                counter("webhook.failed", delivery.eventType()).increment();
            }
        } catch (Exception e) {
            String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.warn("webhook error delivery={} attempt={}/{} error={}",
                    delivery.deliveryId(), attempt, delivery.maxAttempts(), msg);
            repo.markFailed(delivery.deliveryId(), attempt, delivery.maxAttempts(), msg);
            counter("webhook.failed", delivery.eventType()).increment();
        }
    }

    private Counter counter(String name, String eventType) {
        return Counter.builder(name)
                .tag("event_type", eventType)
                .register(meter);
    }

    // ── HMAC-SHA256 signing ──────────────────────────────────────────────────

    static String sign(String payload, String hexSecret) {
        try {
            byte[] key = HexFormat.of().parseHex(hexSecret);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC signing failed", e);
        }
    }
}
