package io.payments.orchestrator.service;

import java.time.Instant;
import java.util.UUID;

/**
 * Minimal JSON payloads for payment state-change webhooks.
 *
 * <p>A real system would use a Jackson ObjectMapper and a stable event schema.
 */
final class PaymentEvents {

    private PaymentEvents() {
    }

    static String json(UUID paymentId, String status) {
        return "{\"payment_id\":\"" + paymentId + "\",\"status\":\"" + status
                + "\",\"occurred_at\":\"" + Instant.now() + "\"}";
    }
}
