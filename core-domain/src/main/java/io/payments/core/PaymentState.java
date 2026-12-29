package io.payments.core;

/**
 * Immutable payment state. Every state is a value; transitions return a new state.
 */
public sealed interface PaymentState
        permits Created, Pending, Authorized, Captured, RefundPending, Failed, Refunded {

    String name();
}
