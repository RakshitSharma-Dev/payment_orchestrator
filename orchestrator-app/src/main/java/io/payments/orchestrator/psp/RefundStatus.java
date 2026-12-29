package io.payments.orchestrator.psp;

public sealed interface RefundStatus {

    record Refunded(String refundRef) implements RefundStatus {
    }

    record NotRefunded() implements RefundStatus {
    }

    record Unknown(String detail) implements RefundStatus {
    }
}
