package io.payments.core;

import java.util.Objects;

public record Failed(FailureReason reason) implements PaymentState {
    public Failed {
        Objects.requireNonNull(reason, "reason");
    }

    @Override
    public String name() {
        return "FAILED";
    }
}
