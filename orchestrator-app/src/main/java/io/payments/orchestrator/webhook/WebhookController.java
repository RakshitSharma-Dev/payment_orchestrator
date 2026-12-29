package io.payments.orchestrator.webhook;

import io.payments.orchestrator.auth.ApiKeyFilter;
import io.payments.orchestrator.service.ForbiddenException;
import io.payments.orchestrator.service.PaymentNotFoundException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * REST API for managing webhook subscriptions.
 *
 * <pre>
 *   POST   /webhooks              – register a URL
 *   GET    /webhooks              – list own subscriptions
 *   DELETE /webhooks/{id}        – unsubscribe
 * </pre>
 *
 * The {@code Authorization} header (processed by {@code ApiKeyFilter}) is used
 * to scope subscriptions to the authenticated merchant.
 */
@RestController
@RequestMapping("/webhooks")
public class WebhookController {

    private static final Pattern HEX_SECRET = Pattern.compile("(?i)[0-9a-f]{32,}");

    private final WebhookRepository repo;

    public WebhookController(WebhookRepository repo) {
        this.repo = repo;
    }

    @PostMapping
    public ResponseEntity<WebhookSubscription> register(
            @RequestAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE) String merchantId,
            @RequestBody RegisterRequest body) {

        if (body.url() == null || body.url().isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        // Minimal URL validation — full validation happens at delivery time
        if (!body.url().startsWith("http://") && !body.url().startsWith("https://")) {
            return ResponseEntity.badRequest().build();
        }
        // Secrets are HMAC-SHA256 keys in hex, so validate the caller's value now
        // instead of failing later in the background delivery loop.
        String secret = (body.secret() != null && !body.secret().isBlank())
                ? body.secret()
                : UUID.randomUUID().toString().replace("-", "");
        if (!HEX_SECRET.matcher(secret).matches() || secret.length() % 2 != 0) {
            return ResponseEntity.badRequest().build();
        }

        WebhookSubscription sub = repo.insert(UUID.randomUUID(), merchantId, body.url(), secret);
        return ResponseEntity.status(HttpStatus.CREATED).body(sub);
    }

    @GetMapping
    public ResponseEntity<List<WebhookSubscriptionView>> list(
            @RequestAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE) String merchantId) {
        return ResponseEntity.ok(repo.findByMerchant(merchantId).stream()
                .map(WebhookSubscriptionView::from)
                .toList());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, String>> delete(
            @RequestAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE) String merchantId,
            @PathVariable UUID id) {

        WebhookSubscription sub;
        try {
            sub = repo.findSubscription(id);
        } catch (EmptyResultDataAccessException e) {
            throw new PaymentNotFoundException(id); // reuse 404 semantics
        }
        if (!sub.merchantId().equals(merchantId)) {
            throw new ForbiddenException("Not your subscription");
        }
        repo.delete(id);
        return ResponseEntity.ok(Map.of("deleted", id.toString()));
    }

    public record RegisterRequest(String url, String secret) {
    }
}
