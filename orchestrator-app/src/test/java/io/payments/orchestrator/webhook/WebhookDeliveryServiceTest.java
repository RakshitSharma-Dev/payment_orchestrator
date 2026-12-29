package io.payments.orchestrator.webhook;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.payments.orchestrator.cluster.ClusterLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebhookDeliveryServiceTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final String PAYLOAD = "{\"payment_id\":\"abc\",\"status\":\"CAPTURED\"}";

    private final WebhookRepository repo = mock(WebhookRepository.class);
    private final ClusterLock clusterLock = mock(ClusterLock.class);
    private final WebhookDeliveryService service =
            new WebhookDeliveryService(repo, new SimpleMeterRegistry(), clusterLock, 5000);

    private final AtomicReference<String> receivedBody = new AtomicReference<>();
    private final AtomicReference<String> receivedSignature = new AtomicReference<>();

    private HttpServer server;
    private int port;

    @BeforeEach
    void startServer() throws IOException {
        when(clusterLock.tryRun(anyString(), anyLong(), any(Runnable.class))).thenAnswer(invocation -> {
            ((Runnable) invocation.getArgument(2)).run();
            return true;
        });
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            receivedSignature.set(exchange.getRequestHeaders().getFirst("X-Webhook-Signature"));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/fail", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        port = server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void signsAndDeliversPayload() {
        UUID deliveryId = enqueueDelivery("/hook", SECRET);

        service.dispatch();

        verify(repo).markDelivered(eq(deliveryId), eq("200"));
        assertThat(receivedBody.get()).isEqualTo(PAYLOAD);
        assertThat(receivedSignature.get())
                .isEqualTo("sha256=" + WebhookDeliveryService.sign(PAYLOAD, SECRET));
    }

    @Test
    void non2xxSchedulesRetry() {
        UUID deliveryId = enqueueDelivery("/fail", SECRET);

        service.dispatch();

        verify(repo).markFailed(eq(deliveryId), eq(1), eq(5), eq("http-503"));
    }

    @Test
    void invalidSecretFailsDeliveryInsteadOfKillingTheBatch() {
        UUID deliveryId = enqueueDelivery("/hook", "not-hex");

        service.dispatch();

        verify(repo).markFailed(eq(deliveryId), eq(1), eq(5), startsWith("bad-secret:"));
    }

    private UUID enqueueDelivery(String path, String secret) {
        UUID deliveryId = UUID.randomUUID();
        WebhookDelivery delivery = new WebhookDelivery(
                deliveryId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "payment.captured",
                PAYLOAD,
                "http://127.0.0.1:" + port + path,
                secret,
                0,
                5);
        when(repo.pollDue(anyInt())).thenReturn(List.of(delivery));
        return deliveryId;
    }
}
