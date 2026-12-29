package io.payments.orchestrator.service;

import io.payments.orchestrator.api.PaymentResponse;

public record CreateResult(boolean created, PaymentResponse payment) {
}
