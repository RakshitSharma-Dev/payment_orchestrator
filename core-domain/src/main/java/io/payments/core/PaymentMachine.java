package io.payments.core;

/**
 * Pure transition function. Given a state and an event it returns either the next
 * state or a {@link TransitionError}. No clocks, no I/O, no mutation.
 */
public final class PaymentMachine {

    private PaymentMachine() {
    }

    public static Result<PaymentState, TransitionError> apply(PaymentState state, PaymentEvent event) {
        return switch (state) {
            case Created created -> switch (event) {
                case PaymentEvent.AuthSucceeded e -> Result.ok(new Authorized(e.pspRef()));
                case PaymentEvent.AuthFailed e -> Result.ok(new Failed(e.reason()));
                case PaymentEvent.OutcomeUnknown e -> Result.ok(new Pending(e.psp()));
                default -> illegal(state, event);
            };
            case Pending pending -> switch (event) {
                case PaymentEvent.AuthSucceeded e -> Result.ok(new Authorized(e.pspRef()));
                case PaymentEvent.AuthFailed e -> Result.ok(new Failed(e.reason()));
                default -> illegal(state, event);
            };
            case Authorized authorized -> switch (event) {
                case PaymentEvent.CaptureRequested e -> Result.ok(new Captured(authorized.pspRef()));
                case PaymentEvent.VoidRequested e -> Result.ok(new Failed(FailureReason.VOIDED));
                default -> illegal(state, event);
            };
            case Captured captured -> switch (event) {
                case PaymentEvent.RefundRequested e -> Result.ok(new Refunded(captured.pspRef()));
                case PaymentEvent.RefundOutcomeUnknown e -> Result.ok(new RefundPending(captured.pspRef()));
                default -> illegal(state, event);
            };
            case RefundPending refundPending -> switch (event) {
                case PaymentEvent.RefundRequested e -> Result.ok(new Refunded(refundPending.pspRef()));
                default -> illegal(state, event);
            };
            case Failed failed -> illegal(state, event);
            case Refunded refunded -> illegal(state, event);
        };
    }

    private static Result<PaymentState, TransitionError> illegal(PaymentState state, PaymentEvent event) {
        return Result.err(new TransitionError(
                "Illegal transition: %s + %s".formatted(state.name(), event.getClass().getSimpleName())));
    }
}
