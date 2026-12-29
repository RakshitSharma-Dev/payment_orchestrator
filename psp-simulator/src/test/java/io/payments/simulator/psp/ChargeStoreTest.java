package io.payments.simulator.psp;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChargeStoreTest {

    @Test
    void refundIsIdempotentAndOnlyAppliesToExistingCharges() {
        ChargeStore store = new ChargeStore();

        assertThat(store.refund("psp-a", "pay-1")).isEmpty();

        ChargeStore.Charge charge = store.recordIfAbsent("psp-a", "pay-1", 500);
        assertThat(charge.refunded()).isFalse();
        assertThat(charge.refundRef()).isNull();

        ChargeStore.Charge first = store.refund("psp-a", "pay-1").orElseThrow();
        assertThat(first.refunded()).isTrue();
        assertThat(first.refundRef()).startsWith("rf_");

        ChargeStore.Charge second = store.refund("psp-a", "pay-1").orElseThrow();
        assertThat(second.refundRef()).isEqualTo(first.refundRef());
        assertThat(store.find("psp-a", "pay-1").orElseThrow().refunded()).isTrue();
        assertThat(store.find("psp-b", "pay-1")).isEmpty();
    }

    @Test
    void settlementFeedIsScopedToThePsp() {
        ChargeStore store = new ChargeStore();
        store.recordIfAbsent("psp-a", "pay-1", 500);
        store.recordIfAbsent("psp-b", "pay-2", 700);

        assertThat(store.allForPsp("psp-a"))
                .extracting(ChargeStore.Charge::paymentId)
                .containsExactly("pay-1");
        assertThat(store.allForPsp("psp-b"))
                .extracting(ChargeStore.Charge::paymentId)
                .containsExactly("pay-2");
    }
}
