package io.payments.core;

import java.util.Objects;

public record Captured(String pspRef) implements PaymentState {
    public Captured {
        Objects.requireNonNull(pspRef, "pspRef");
    }

    @Override
    public String name() {
        return "CAPTURED";
    }
}
