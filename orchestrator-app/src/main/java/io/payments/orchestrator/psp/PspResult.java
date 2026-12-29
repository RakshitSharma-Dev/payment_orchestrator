package io.payments.orchestrator.psp;

import io.payments.core.FailureReason;

public sealed interface PspResult {

    record Success(String pspRef) implements PspResult {
    }

    record Decline(FailureReason reason, String detail) implements PspResult {
    }

    record Technical(String detail) implements PspResult {
    }

    record Timeout(String detail) implements PspResult {
    }
}
