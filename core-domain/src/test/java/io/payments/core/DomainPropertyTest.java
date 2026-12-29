package io.payments.core;

import io.payments.core.ledger.LedgerEntries;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;

import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DomainPropertyTest {

    @Property(tries = 500)
    void captureLedgerAlwaysBalances(@ForAll @LongRange(min = 1, max = 1_000_000_000) long amountMinor) {
        assertThat(LedgerEntries.isBalanced(LedgerEntries.capture(UUID.randomUUID(), amountMinor))).isTrue();
    }

    @Property(tries = 500)
    void refundLedgerAlwaysBalances(@ForAll @LongRange(min = 1, max = 1_000_000_000) long amountMinor) {
        assertThat(LedgerEntries.isBalanced(LedgerEntries.refund(UUID.randomUUID(), amountMinor))).isTrue();
    }

    @Property(tries = 500)
    void randomEventSequencesNeverReachAnUnknownState(@ForAll @LongRange(min = 0, max = 1_000_000) long seed) {
        Random random = new Random(seed);
        PaymentState state = new Created();

        for (int i = 0; i < 40; i++) {
            PaymentEvent event = randomEvent(random);
            Result<PaymentState, TransitionError> result = PaymentMachine.apply(state, event);
            if (result.isOk()) {
                state = result.orElseThrow();
            }
        }

        assertThat(state).isInstanceOfAny(
                Created.class, Pending.class, Authorized.class, Captured.class,
                RefundPending.class, Failed.class, Refunded.class);
        assertThat(state.name()).isIn(
                "CREATED", "PENDING", "AUTHORIZED", "CAPTURED", "REFUND_PENDING", "FAILED", "REFUNDED");
    }

    @Property(tries = 200)
    void terminalStatesNeverTransition(@ForAll @LongRange(min = 0, max = 1_000_000) long seed) {
        Random random = new Random(seed);
        List<PaymentState> terminals = List.of(
                new Failed(FailureReason.TECHNICAL),
                new Failed(FailureReason.HARD_DECLINE),
                new Refunded("psp_ref"));

        for (PaymentState terminal : terminals) {
            for (int i = 0; i < 20; i++) {
                assertThat(PaymentMachine.apply(terminal, randomEvent(random)).isOk()).isFalse();
            }
        }
    }

    private static PaymentEvent randomEvent(Random random) {
        return switch (random.nextInt(7)) {
            case 0 -> new PaymentEvent.AuthSucceeded("psp_ref_" + random.nextInt(1000));
            case 1 -> new PaymentEvent.AuthFailed(FailureReason.values()[random.nextInt(3)]);
            case 2 -> new PaymentEvent.CaptureRequested();
            case 3 -> new PaymentEvent.VoidRequested();
            case 4 -> new PaymentEvent.RefundRequested();
            case 5 -> new PaymentEvent.OutcomeUnknown("psp-" + random.nextInt(3));
            default -> new PaymentEvent.RefundOutcomeUnknown();
        };
    }
}
