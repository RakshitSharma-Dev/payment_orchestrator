package io.payments.core;

public record Created() implements PaymentState {
    @Override
    public String name() {
        return "CREATED";
    }
}
