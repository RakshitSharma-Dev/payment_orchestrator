package io.payments.core.ledger;

import java.util.List;
import java.util.UUID;

/**
 * Pure generation of balanced double-entry pairs.
 *
 * <p>Capture: DEBIT psp_settlement, CREDIT merchant_payable.
 * <p>Refund: DEBIT merchant_payable, CREDIT psp_settlement.
 */
public final class LedgerEntries {

    private LedgerEntries() {
    }

    public static List<LedgerEntry> capture(UUID paymentId, long amountMinor) {
        return List.of(
                new LedgerEntry(paymentId, Accounts.PSP_SETTLEMENT, Direction.DEBIT, amountMinor, EntryKind.CAPTURE),
                new LedgerEntry(paymentId, Accounts.MERCHANT_PAYABLE, Direction.CREDIT, amountMinor, EntryKind.CAPTURE));
    }

    public static List<LedgerEntry> refund(UUID paymentId, long amountMinor) {
        return List.of(
                new LedgerEntry(paymentId, Accounts.MERCHANT_PAYABLE, Direction.DEBIT, amountMinor, EntryKind.REFUND),
                new LedgerEntry(paymentId, Accounts.PSP_SETTLEMENT, Direction.CREDIT, amountMinor, EntryKind.REFUND));
    }

    public static long net(List<LedgerEntry> entries) {
        return entries.stream().mapToLong(LedgerEntry::signedAmountMinor).sum();
    }

    public static boolean isBalanced(List<LedgerEntry> entries) {
        return net(entries) == 0;
    }
}
