package io.payments.orchestrator.psp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.payments.core.FailureReason;
import io.payments.orchestrator.config.AppProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class HttpPspGateway implements PspGateway {

    private final RestClient client;
    private final ObjectMapper mapper;
    private final String baseUrl;

    public HttpPspGateway(AppProperties properties, ObjectMapper mapper) {
        this.mapper = mapper;
        this.baseUrl = properties.psp().simulatorUrl().replaceAll("/+$", "");

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.psp().connectTimeoutMs()))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMillis(properties.psp().readTimeoutMs()));
        this.client = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public PspResult authorize(String psp, AuthorizeRequest request) {
        String url = baseUrl + "/psp/" + psp + "/authorize";
        try {
            String body = client.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "paymentId", request.paymentId().toString(),
                            "amountMinor", request.amountMinor(),
                            "currency", request.currency(),
                            "methodToken", request.methodToken()))
                    .retrieve()
                    .body(String.class);

            JsonNode node = mapper.readTree(body);
            return new PspResult.Success(node.path("pspRef").asText());
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status >= 500) {
                return new PspResult.Technical("PSP " + psp + " returned " + status);
            }
            String errorClass = parseErrorClass(e.getResponseBodyAsString());
            if ("HARD_DECLINE".equals(errorClass)) {
                return new PspResult.Decline(FailureReason.HARD_DECLINE, e.getResponseBodyAsString());
            }
            if ("SOFT_DECLINE".equals(errorClass)) {
                return new PspResult.Decline(FailureReason.SOFT_DECLINE, e.getResponseBodyAsString());
            }
            return new PspResult.Technical("PSP " + psp + " returned " + status);
        } catch (ResourceAccessException e) {
            if (isTimeout(e)) {
                return new PspResult.Timeout("PSP " + psp + " timed out: " + e.getMessage());
            }
            return new PspResult.Technical("PSP " + psp + " connection error: " + e.getMessage());
        } catch (Exception e) {
            return new PspResult.Technical("PSP " + psp + " client error: " + e.getMessage());
        }
    }

    @Override
    public PspStatus status(String psp, UUID paymentId) {
        String url = baseUrl + "/psp/" + psp + "/payments/" + paymentId;
        try {
            String body = client.get().uri(url).retrieve().body(String.class);
            JsonNode node = mapper.readTree(body);
            if (node.path("charged").asBoolean(false)) {
                return new PspStatus.Charged(node.path("pspRef").asText());
            }
            return new PspStatus.NotCharged();
        } catch (Exception e) {
            return new PspStatus.Unknown("Status check failed for " + psp + ": " + e.getMessage());
        }
    }

    @Override
    public RefundResult refund(String psp, UUID paymentId, long amountMinor, String currency, String methodToken) {
        String url = baseUrl + "/psp/" + psp + "/refund";
        try {
            String body = client.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "paymentId", paymentId.toString(),
                            "amountMinor", amountMinor,
                            "currency", currency == null ? "" : currency,
                            "methodToken", methodToken == null ? "" : methodToken))
                    .retrieve()
                    .body(String.class);

            JsonNode node = mapper.readTree(body);
            return new RefundResult.Success(node.path("refundRef").asText());
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status >= 500) {
                return new RefundResult.Technical("PSP " + psp + " returned " + status);
            }
            String errorClass = parseErrorClass(e.getResponseBodyAsString());
            if ("HARD_DECLINE".equals(errorClass)) {
                return new RefundResult.Decline(FailureReason.HARD_DECLINE, e.getResponseBodyAsString());
            }
            if ("SOFT_DECLINE".equals(errorClass)) {
                return new RefundResult.Decline(FailureReason.SOFT_DECLINE, e.getResponseBodyAsString());
            }
            return new RefundResult.Technical("PSP " + psp + " returned " + status);
        } catch (ResourceAccessException e) {
            if (isTimeout(e)) {
                return new RefundResult.Timeout("PSP " + psp + " refund timed out: " + e.getMessage());
            }
            return new RefundResult.Technical("PSP " + psp + " connection error: " + e.getMessage());
        } catch (Exception e) {
            return new RefundResult.Technical("PSP " + psp + " client error: " + e.getMessage());
        }
    }

    @Override
    public RefundStatus refundStatus(String psp, UUID paymentId) {
        String url = baseUrl + "/psp/" + psp + "/payments/" + paymentId;
        try {
            String body = client.get().uri(url).retrieve().body(String.class);
            JsonNode node = mapper.readTree(body);
            if (node.path("refunded").asBoolean(false)) {
                return new RefundStatus.Refunded(node.path("refundRef").asText());
            }
            return new RefundStatus.NotRefunded();
        } catch (Exception e) {
            return new RefundStatus.Unknown("Refund status check failed for " + psp + ": " + e.getMessage());
        }
    }

    @Override
    public PspSettlements settlements(String psp) {
        String url = baseUrl + "/psp/" + psp + "/settlements";
        try {
            String body = client.get().uri(url).retrieve().body(String.class);
            JsonNode root = mapper.readTree(body);
            List<SettlementRecord> records = new ArrayList<>();
            for (JsonNode node : root.path("settlements")) {
                String paymentId = node.path("paymentId").asText("");
                if (paymentId.isBlank()) {
                    continue;
                }
                records.add(new SettlementRecord(
                        psp,
                        UUID.fromString(paymentId),
                        node.path("pspRef").asText(),
                        node.path("amountMinor").asLong(),
                        node.path("refunded").asBoolean(false),
                        node.hasNonNull("refundRef") ? node.get("refundRef").asText() : null));
            }
            return new PspSettlements.Available(psp, records);
        } catch (RestClientResponseException e) {
            return new PspSettlements.Unavailable(psp,
                    "settlement feed returned " + e.getStatusCode().value());
        } catch (Exception e) {
            return new PspSettlements.Unavailable(psp,
                    "settlement feed failed: " + e.getMessage());
        }
    }

    private String parseErrorClass(String body) {
        try {
            return mapper.readTree(body).path("errorClass").asText("");
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isTimeout(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof HttpTimeoutException || current instanceof SocketTimeoutException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && (message.toLowerCase().contains("timed out") || message.toLowerCase().contains("timeout"))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
