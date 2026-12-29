package io.payments.simulator.psp;

public record AuthorizeRequest(
        String paymentId,
        long amountMinor,
        String currency,
        String methodToken) {
}
