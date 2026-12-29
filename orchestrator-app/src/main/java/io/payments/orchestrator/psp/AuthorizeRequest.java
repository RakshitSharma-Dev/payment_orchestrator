package io.payments.orchestrator.psp;

import java.util.UUID;

public record AuthorizeRequest(
        UUID paymentId,
        long amountMinor,
        String currency,
        String methodToken) {
}
