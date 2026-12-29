package io.payments.core.ledger;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerEntriesTest {

    private final UUID paymentId = UUID.randomUUID();

    @Test
    void captureProducesBalancedPair() {
        List<LedgerEntry> entries = LedgerEntries.capture(paymentId, 1999);

        assertThat(entries).hasSize(2);
        assertThat(LedgerEntries.net(entries)).isZero();
        assertThat(entries).extracting(LedgerEntry::account)
                .containsExactlyInAnyOrder(Accounts.PSP_SETTLEMENT, Accounts.MERCHANT_PAYABLE);
    }

    @Test
    void refundReversesCapture() {
        List<LedgerEntry> entries = LedgerEntries.refund(paymentId, 1999);

        assertThat(entries).hasSize(2);
        assertThat(LedgerEntries.net(entries)).isZero();
        assertThat(entries.get(0).direction()).isEqualTo(Direction.DEBIT);
        assertThat(entries.get(0).account()).isEqualTo(Accounts.MERCHANT_PAYABLE);
        assertThat(entries.get(1).direction()).isEqualTo(Direction.CREDIT);
        assertThat(entries.get(1).account()).isEqualTo(Accounts.PSP_SETTLEMENT);
    }

    @Test
    void capturePlusRefundNetsToZero() {
        List<LedgerEntry> all = new java.util.ArrayList<>();
        all.addAll(LedgerEntries.capture(paymentId, 500));
        all.addAll(LedgerEntries.refund(paymentId, 500));

        assertThat(LedgerEntries.net(all)).isZero();
    }
}
