package io.payments.orchestrator.webhook;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WebhookControllerTest {

    private final WebhookRepository repo = mock(WebhookRepository.class);
    private final WebhookController controller = new WebhookController(repo);

    @Test
    void listDoesNotExposeTheSigningSecret() {
        WebhookSubscription subscription = new WebhookSubscription(
                UUID.randomUUID(), "merchant-a", "https://example.test/hook", "secret", true);
        when(repo.findByMerchant("merchant-a")).thenReturn(List.of(subscription));

        var response = controller.list("merchant-a");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).singleElement().satisfies(view -> {
            assertThat(view.id()).isEqualTo(subscription.id());
            assertThat(view.merchantId()).isEqualTo("merchant-a");
            assertThat(view.url()).isEqualTo("https://example.test/hook");
            assertThat(view.enabled()).isTrue();
        });
    }

    @Test
    void rejectsNonHexSecrets() {
        var response = controller.register("merchant-a",
                new WebhookController.RegisterRequest("https://example.test/hook", "not-hex"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(repo);
    }

    @Test
    void registersValidSubscriptions() {
        UUID id = UUID.randomUUID();
        WebhookSubscription subscription = new WebhookSubscription(
                id, "merchant-a", "https://example.test/hook", "0123456789abcdef0123456789abcdef", true);
        when(repo.insert(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("merchant-a"),
                org.mockito.ArgumentMatchers.eq("https://example.test/hook"),
                org.mockito.ArgumentMatchers.eq("0123456789abcdef0123456789abcdef")))
                .thenReturn(subscription);

        var response = controller.register("merchant-a",
                new WebhookController.RegisterRequest(
                        "https://example.test/hook", "0123456789abcdef0123456789abcdef"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().id()).isEqualTo(id);
    }
}
