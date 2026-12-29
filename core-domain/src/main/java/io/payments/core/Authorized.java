package io.payments.core;

import java.util.Objects;

public record Authorized(String pspRef) implements PaymentState {
    public Authorized {
        Objects.requireNonNull(pspRef, "pspRef");
    }

    @Override
    public String name() {
        return "AUTHORIZED";
    }
}
