package io.payments.core;

import java.util.Objects;

public record Refunded(String pspRef) implements PaymentState {
    public Refunded {
        Objects.requireNonNull(pspRef, "pspRef");
    }

    @Override
    public String name() {
        return "REFUNDED";
    }
}
