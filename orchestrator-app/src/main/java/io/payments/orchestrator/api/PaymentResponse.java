package io.payments.orchestrator.api;

import io.payments.orchestrator.persistence.AttemptRow;
import io.payments.orchestrator.persistence.PaymentRow;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record PaymentResponse(
        UUID id,
        String merchantId,
        long amountMinor,
        String currency,
        String methodToken,
        String status,
        String psp,
        String pspRef,
        Instant createdAt,
        Instant updatedAt,
        List<AttemptResponse> attempts) {

    public static PaymentResponse from(PaymentRow payment, List<AttemptRow> attempts) {
        return new PaymentResponse(
                payment.id(),
                payment.merchantId(),
                payment.amountMinor(),
                payment.currency(),
                payment.methodToken(),
                payment.status(),
                payment.psp(),
                payment.pspRef(),
                payment.createdAt(),
                payment.updatedAt(),
                attempts.stream().map(AttemptResponse::from).toList());
    }
}
