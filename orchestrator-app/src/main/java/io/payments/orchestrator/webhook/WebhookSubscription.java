package io.payments.orchestrator.webhook;

import java.util.UUID;

/**
 * A registered endpoint belonging to a merchant.
 */
public record WebhookSubscription(
        UUID id,
        String merchantId,
        String url,
        String secret,
        boolean enabled) {
}
