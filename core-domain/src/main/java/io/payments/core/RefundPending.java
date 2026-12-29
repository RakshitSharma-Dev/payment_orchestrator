package io.payments.core;

import java.util.Objects;

/**
 * A refund was submitted but the PSP has not confirmed it yet. The ledger
 * reversal is written only after reconciliation confirms the refund.
 */
public record RefundPending(String pspRef) implements PaymentState {

    public RefundPending {
        Objects.requireNonNull(pspRef, "pspRef");
    }

    @Override
    public String name() {
        return "REFUND_PENDING";
    }
}
