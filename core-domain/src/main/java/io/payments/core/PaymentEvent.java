package io.payments.core;

import java.util.Objects;

/**
 * Events that can be applied to a payment. Kept small and sealed so the transition
 * function is exhaustive without reflection or framework code.
 */
public sealed interface PaymentEvent {

    record AuthSucceeded(String pspRef) implements PaymentEvent {
        public AuthSucceeded {
            Objects.requireNonNull(pspRef, "pspRef");
        }
    }

    record AuthFailed(FailureReason reason) implements PaymentEvent {
        public AuthFailed {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record CaptureRequested() implements PaymentEvent {
    }

    record VoidRequested() implements PaymentEvent {
    }

    record RefundRequested() implements PaymentEvent {
    }

    /** The authorize call's outcome is ambiguous; a PSP status check must resolve it. */
    record OutcomeUnknown(String psp) implements PaymentEvent {
        public OutcomeUnknown {
            Objects.requireNonNull(psp, "psp");
        }
    }

    /** The refund call's outcome is ambiguous; the PSP must be queried later. */
    record RefundOutcomeUnknown() implements PaymentEvent {
    }
}
