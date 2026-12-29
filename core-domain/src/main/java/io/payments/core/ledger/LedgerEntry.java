package io.payments.core.ledger;

import java.util.Objects;
import java.util.UUID;

/**
 * An append-only double-entry line. Amounts are always integer minor units.
 */
public record LedgerEntry(
        UUID paymentId,
        String account,
        Direction direction,
        long amountMinor,
        EntryKind kind) {

    public LedgerEntry {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(kind, "kind");
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
    }

    public long signedAmountMinor() {
        return direction == Direction.DEBIT ? amountMinor : -amountMinor;
    }
}
