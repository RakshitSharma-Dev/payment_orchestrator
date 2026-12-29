package io.payments.orchestrator.psp;

import io.payments.core.FailureReason;

public sealed interface RefundResult {

    record Success(String refundRef) implements RefundResult {
    }

    record Decline(FailureReason reason, String detail) implements RefundResult {
    }

    record Technical(String detail) implements RefundResult {
    }

    record Timeout(String detail) implements RefundResult {
    }
}
