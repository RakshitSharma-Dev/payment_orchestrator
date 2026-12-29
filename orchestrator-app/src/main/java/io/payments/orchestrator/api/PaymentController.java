package io.payments.orchestrator.api;

import io.payments.orchestrator.auth.ApiKeyFilter;
import io.payments.orchestrator.service.CreateResult;
import io.payments.orchestrator.service.ForbiddenException;
import io.payments.orchestrator.service.PaymentService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/payments")
public class PaymentController {

    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> create(
            @RequestAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE) String merchantId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CreatePaymentRequest request) {

        if (idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key must not be blank");
        }
        if (!merchantId.equals(request.merchantId())) {
            throw new ForbiddenException("merchant_id does not match the API key");
        }

        CreateResult result = payments.create(merchantId, idempotencyKey, request);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result.payment());
    }

    @GetMapping("/{id}")
    public PaymentResponse get(
            @RequestAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE) String merchantId,
            @PathVariable UUID id) {
        return payments.get(id, merchantId);
    }

    @PostMapping("/{id}/capture")
    public PaymentResponse capture(
            @RequestAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE) String merchantId,
            @PathVariable UUID id) {
        return payments.capture(id, merchantId);
    }

    @PostMapping("/{id}/refund")
    public PaymentResponse refund(
            @RequestAttribute(ApiKeyFilter.MERCHANT_ATTRIBUTE) String merchantId,
            @PathVariable UUID id) {
        return payments.refund(id, merchantId);
    }
}
