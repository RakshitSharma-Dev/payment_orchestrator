package io.payments.simulator.psp;

public record RefundRequest(
        String paymentId,
        long amountMinor,
        String currency,
        String methodToken) {
}
