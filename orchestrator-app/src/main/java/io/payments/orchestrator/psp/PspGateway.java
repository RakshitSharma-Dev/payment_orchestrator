package io.payments.orchestrator.psp;

import java.util.UUID;

public interface PspGateway {

    PspResult authorize(String psp, AuthorizeRequest request);

    /**
     * Used after an ambiguous timeout. Only if this confirms the payment was NOT
     * charged may the orchestrator retry on another PSP.
     */
    PspStatus status(String psp, UUID paymentId);

    /**
     * Submit a refund. The local ledger reversal is written only after this
     * returns a confirmed success.
     */
    RefundResult refund(String psp, UUID paymentId, long amountMinor, String currency, String methodToken);

    /**
     * Used after an ambiguous refund. Confirms whether the PSP actually refunded.
     */
    RefundStatus refundStatus(String psp, UUID paymentId);

    /**
     * Settlement feed used by the periodic audit. It must include every charge
     * the PSP believes it has, plus whether that charge was refunded.
     */
    PspSettlements settlements(String psp);
}
