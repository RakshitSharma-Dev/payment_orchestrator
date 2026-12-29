package io.payments.orchestrator.auth;

import io.payments.orchestrator.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ApiKeyFilterTest {

    private final ApiKeyFilter filter = new ApiKeyFilter(new AppProperties(
            new AppProperties.Auth(Map.of("merchant-a", "key-a")),
            null, null, null, null));

    @Test
    void protectsPaymentsAndWebhooksButNotActuator() {
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/payments"))).isFalse();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/webhooks"))).isFalse();
        assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/actuator/health"))).isTrue();
    }

    @Test
    void setsTheMerchantAttributeUsedByControllers() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/webhooks");
        request.addHeader("Authorization", "key-a");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(request.getAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE)).isEqualTo("merchant-a");
    }

    @Test
    void rejectsMissingAuthorization() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/webhooks");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(401);
    }
}
