package io.payments.orchestrator.webhook;

import java.util.UUID;

/**
 * A payload queued for delivery to a subscriber.
 *
 * @param deliveryId      PK of the webhook_deliveries row
 * @param subscriptionId  FK to webhook_subscriptions
 * @param paymentId       payment this event is about
 * @param eventType       e.g. {@code payment.captured}
 * @param payload         JSON body to POST
 * @param url             subscriber's endpoint
 * @param secret          HMAC signing key (hex)
 * @param attempts        how many delivery attempts have been made so far
 * @param maxAttempts     stop retrying after this many failures
 */
public record WebhookDelivery(
        UUID deliveryId,
        UUID subscriptionId,
        UUID paymentId,
        String eventType,
        String payload,
        String url,
        String secret,
        int attempts,
        int maxAttempts) {
}
