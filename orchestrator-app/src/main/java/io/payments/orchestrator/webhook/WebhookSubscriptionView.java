package io.payments.orchestrator.webhook;

import java.util.UUID;

public record WebhookSubscriptionView(
        UUID id,
        String merchantId,
        String url,
        boolean enabled) {

    static WebhookSubscriptionView from(WebhookSubscription subscription) {
        return new WebhookSubscriptionView(
                subscription.id(),
                subscription.merchantId(),
                subscription.url(),
                subscription.enabled());
    }
}
