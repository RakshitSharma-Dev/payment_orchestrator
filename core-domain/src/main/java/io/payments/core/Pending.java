package io.payments.core;

import java.util.Objects;

/**
 * The PSP was called but the outcome is unknown (for example an ambiguous
 * timeout with a failed status check). A reconciliation worker must resolve it
 * before the payment can be considered final.
 */
public record Pending(String psp) implements PaymentState {

    public Pending {
        Objects.requireNonNull(psp, "psp");
    }

    @Override
    public String name() {
        return "PENDING";
    }
}
