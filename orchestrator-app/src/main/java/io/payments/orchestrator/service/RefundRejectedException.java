package io.payments.orchestrator.service;

public class RefundRejectedException extends RuntimeException {

    public RefundRejectedException(String message) {
        super(message);
    }
}
