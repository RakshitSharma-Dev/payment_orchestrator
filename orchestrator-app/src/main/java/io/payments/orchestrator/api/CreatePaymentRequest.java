package io.payments.orchestrator.api;

public record CreatePaymentRequest(
        long amountMinor,
        String currency,
        String methodToken,
        String merchantId) {
}
