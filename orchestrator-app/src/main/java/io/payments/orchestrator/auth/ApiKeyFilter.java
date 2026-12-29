package io.payments.orchestrator.auth;

import io.payments.orchestrator.config.AppProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Static API key auth for the demo: Authorization: key-a (or "ApiKey key-a").
 * The key resolves to a merchant id, which the controller cross-checks against the body.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiKeyFilter extends OncePerRequestFilter {

    public static final String MERCHANT_ATTRIBUTE = "authenticatedMerchantId";

    private final Map<String, String> merchantToKey;

    public ApiKeyFilter(AppProperties properties) {
        this.merchantToKey = properties.auth().merchants();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith("/payments") && !path.startsWith("/webhooks");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String header = request.getHeader("Authorization");
        if (header == null || header.isBlank()) {
            unauthorized(response, "Missing Authorization header");
            return;
        }

        String presented = header.startsWith("ApiKey ") ? header.substring("ApiKey ".length()).trim() : header.trim();
        String merchant = resolveMerchant(presented);
        if (merchant == null) {
            unauthorized(response, "Invalid API key");
            return;
        }

        request.setAttribute(MERCHANT_ATTRIBUTE, merchant);
        filterChain.doFilter(request, response);
    }

    private String resolveMerchant(String presented) {
        for (Map.Entry<String, String> entry : merchantToKey.entrySet()) {
            if (MessageDigest.isEqual(
                    entry.getValue().getBytes(StandardCharsets.UTF_8),
                    presented.getBytes(StandardCharsets.UTF_8))) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static void unauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"unauthorized\",\"message\":\"%s\"}".formatted(message));
    }
}
