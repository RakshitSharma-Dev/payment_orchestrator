package io.payments.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentMachineTest {

    private static final String PSP_REF = "psp_ref_1";

    private static final List<PaymentState> STATES = List.of(
            new Created(),
            new Pending("psp-a"),
            new Authorized(PSP_REF),
            new Captured(PSP_REF),
            new RefundPending(PSP_REF),
            new Failed(FailureReason.HARD_DECLINE),
            new Refunded(PSP_REF));

    private static final List<PaymentEvent> EVENTS = List.of(
            new PaymentEvent.AuthSucceeded(PSP_REF),
            new PaymentEvent.AuthFailed(FailureReason.SOFT_DECLINE),
            new PaymentEvent.CaptureRequested(),
            new PaymentEvent.VoidRequested(),
            new PaymentEvent.RefundRequested(),
            new PaymentEvent.OutcomeUnknown("psp-a"),
            new PaymentEvent.RefundOutcomeUnknown());

    @Test
    void createdAuthSucceededBecomesAuthorized() {
        Result<PaymentState, TransitionError> result =
                PaymentMachine.apply(new Created(), new PaymentEvent.AuthSucceeded(PSP_REF));

        assertThat(result.orElseThrow()).isEqualTo(new Authorized(PSP_REF));
    }

    @Test
    void createdAuthFailedBecomesFailed() {
        Result<PaymentState, TransitionError> result =
                PaymentMachine.apply(new Created(), new PaymentEvent.AuthFailed(FailureReason.HARD_DECLINE));

        assertThat(result.orElseThrow()).isEqualTo(new Failed(FailureReason.HARD_DECLINE));
    }

    @Test
    void authorizedCanBeCapturedOrVoided() {
        assertThat(PaymentMachine.apply(new Authorized(PSP_REF), new PaymentEvent.CaptureRequested()).orElseThrow())
                .isEqualTo(new Captured(PSP_REF));
        assertThat(PaymentMachine.apply(new Authorized(PSP_REF), new PaymentEvent.VoidRequested()).orElseThrow())
                .isEqualTo(new Failed(FailureReason.VOIDED));
    }

    @Test
    void capturedCanBeRefunded() {
        assertThat(PaymentMachine.apply(new Captured(PSP_REF), new PaymentEvent.RefundRequested()).orElseThrow())
                .isEqualTo(new Refunded(PSP_REF));
    }

    @Test
    void createdWithUnknownOutcomeBecomesPending() {
        assertThat(PaymentMachine.apply(new Created(), new PaymentEvent.OutcomeUnknown("psp-a")).orElseThrow())
                .isEqualTo(new Pending("psp-a"));
    }

    @Test
    void pendingIsResolvedByASuccessfulOrFailedStatusCheck() {
        assertThat(PaymentMachine.apply(new Pending("psp-a"), new PaymentEvent.AuthSucceeded(PSP_REF)).orElseThrow())
                .isEqualTo(new Authorized(PSP_REF));
        assertThat(PaymentMachine.apply(new Pending("psp-a"), new PaymentEvent.AuthFailed(FailureReason.TECHNICAL)).orElseThrow())
                .isEqualTo(new Failed(FailureReason.TECHNICAL));
    }

    @Test
    void ambiguousRefundBecomesRefundPendingThenRefunded() {
        PaymentState pending = PaymentMachine.apply(
                        new Captured(PSP_REF), new PaymentEvent.RefundOutcomeUnknown())
                .orElseThrow();
        assertThat(pending).isEqualTo(new RefundPending(PSP_REF));
        assertThat(PaymentMachine.apply(pending, new PaymentEvent.RefundRequested()).orElseThrow())
                .isEqualTo(new Refunded(PSP_REF));
    }

    @Test
    void exactlyTheDocumentedTransitionsAreAllowed() {
        int allowed = 0;
        for (PaymentState state : STATES) {
            for (PaymentEvent event : EVENTS) {
                Result<PaymentState, TransitionError> result = PaymentMachine.apply(state, event);
                if (result.isOk()) {
                    allowed++;
                    assertThat(result.orElseThrow()).isInstanceOf(PaymentState.class);
                } else {
                    assertThat(((Result.Err<PaymentState, TransitionError>) result).error().message())
                            .startsWith("Illegal transition:");
                }
            }
        }
        assertThat(allowed).isEqualTo(10);
    }

    @Test
    void terminalStatesRejectEveryEvent() {
        List<PaymentState> terminal = List.of(
                new Failed(FailureReason.TECHNICAL),
                new Refunded(PSP_REF));

        for (PaymentState state : terminal) {
            for (PaymentEvent event : EVENTS) {
                assertThat(PaymentMachine.apply(state, event).isOk())
                        .as("%s + %s", state, event)
                        .isFalse();
            }
        }
    }
}
