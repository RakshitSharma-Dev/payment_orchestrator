package io.payments.simulator.psp;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory record of what each fake PSP actually charged and refunded. This is
 * what makes the timeout trap testable: the charge or refund can exist even if
 * the HTTP response never reached the orchestrator.
 */
@Component
public class ChargeStore {

    public record Charge(
            String psp,
            String paymentId,
            String pspRef,
            long amountMinor,
            Instant createdAt,
            boolean refunded,
            String refundRef) {
    }

    private final ConcurrentHashMap<String, Charge> charges = new ConcurrentHashMap<>();

    public Optional<Charge> find(String psp, String paymentId) {
        return Optional.ofNullable(charges.get(key(psp, paymentId)));
    }

    public Charge recordIfAbsent(String psp, String paymentId, long amountMinor) {
        return charges.computeIfAbsent(key(psp, paymentId),
                ignored -> new Charge(
                        psp, paymentId, "psp_" + UUID.randomUUID(), amountMinor, Instant.now(), false, null));
    }

    /**
     * Refunds an existing charge exactly once. Repeated calls return the same
     * refund reference, which mirrors an idempotent PSP refund API.
     */
    public Optional<Charge> refund(String psp, String paymentId) {
        return Optional.ofNullable(charges.compute(key(psp, paymentId), (ignored, charge) -> {
            if (charge == null || charge.refunded()) {
                return charge;
            }
            return new Charge(
                    charge.psp(),
                    charge.paymentId(),
                    charge.pspRef(),
                    charge.amountMinor(),
                    charge.createdAt(),
                    true,
                    "rf_" + UUID.randomUUID());
        }));
    }

    public List<Charge> allForPsp(String psp) {
        return charges.values().stream()
                .filter(charge -> charge.psp().equals(psp))
                .sorted(Comparator.comparing(Charge::createdAt))
                .toList();
    }

    public int size() {
        return charges.size();
    }

    private static String key(String psp, String paymentId) {
        return psp + "|" + paymentId;
    }
}
