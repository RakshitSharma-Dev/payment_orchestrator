package io.payments.orchestrator.psp;

import java.util.UUID;

public record SettlementRecord(
        String psp,
        UUID paymentId,
        String pspRef,
        long amountMinor,
        boolean refunded,
        String refundRef) {
}
