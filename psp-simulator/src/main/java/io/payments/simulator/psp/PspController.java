package io.payments.simulator.psp;

import io.payments.simulator.chaos.ChaosConfig;
import io.payments.simulator.chaos.ChaosStore;
import io.payments.simulator.config.SimulatorProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Fake PSP endpoints. Behaviour is controlled at runtime through /admin/chaos.
 *
 * <p>Method token prefixes force an outcome, which makes tests and demos deterministic:
 * {@code hard_*} -> HARD_DECLINE, {@code soft_*} -> SOFT_DECLINE, {@code tech_*} -> TECHNICAL.
 */
@RestController
@RequestMapping("/psp/{psp}")
public class PspController {

    private static final Logger log = LoggerFactory.getLogger(PspController.class);

    private final ChaosStore chaos;
    private final ChargeStore charges;
    private final SimulatorProperties properties;

    public PspController(ChaosStore chaos, ChargeStore charges, SimulatorProperties properties) {
        this.chaos = chaos;
        this.charges = charges;
        this.properties = properties;
    }

    @PostMapping("/authorize")
    public ResponseEntity<Map<String, Object>> authorize(
            @PathVariable String psp,
            @RequestBody AuthorizeRequest request) throws InterruptedException {

        chaos.requireKnown(psp);
        validate(request);

        ChaosConfig config = chaos.get(psp);
        if (config.down()) {
            return down();
        }
        ChargeStore.Charge existing = charges.find(psp, request.paymentId()).orElse(null);
        if (existing != null) {
            sleep(config.latencyMs());
            return success(existing);
        }

        if (request.methodToken() != null && request.methodToken().startsWith("timeout_")) {
            ChargeStore.Charge charge = charges.recordIfAbsent(psp, request.paymentId(), request.amountMinor());
            log.warn("psp={} payment={} forced timeout after charging {}", psp, request.paymentId(), charge.pspRef());
            sleep(properties.timeoutDelayMs());
            return success(charge);
        }

        String forced = forcedOutcome(request.methodToken());
        ThreadLocalRandom random = ThreadLocalRandom.current();

        if (forced == null && random.nextDouble() < config.timeoutRate()) {
            ChargeStore.Charge charge = charges.recordIfAbsent(psp, request.paymentId(), request.amountMinor());
            log.warn("psp={} payment={} simulating timeout after charging {}", psp, request.paymentId(), charge.pspRef());
            sleep(properties.timeoutDelayMs());
            return success(charge);
        }

        String outcome = forced;
        if (outcome == null && random.nextDouble() < config.failureRate()) {
            outcome = randomFailure(random);
        }

        if (outcome != null) {
            sleep(config.latencyMs());
            if ("TECHNICAL".equals(outcome)) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(Map.of("status", "ERROR", "errorClass", "TECHNICAL"));
            }
            return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                    .body(Map.of("status", "DECLINED", "errorClass", outcome));
        }

        ChargeStore.Charge charge = charges.recordIfAbsent(psp, request.paymentId(), request.amountMinor());
        sleep(config.latencyMs());
        return success(charge);
    }

    @PostMapping("/refund")
    public ResponseEntity<Map<String, Object>> refund(
            @PathVariable String psp,
            @RequestBody RefundRequest request) throws InterruptedException {

        chaos.requireKnown(psp);
        validateRefund(request);

        ChaosConfig config = chaos.get(psp);
        if (config.down()) {
            return down();
        }
        ChargeStore.Charge charge = charges.find(psp, request.paymentId()).orElse(null);
        if (charge == null) {
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body(Map.of("status", "ERROR", "errorClass", "HARD_DECLINE", "reason", "NOT_CHARGED"));
        }

        if (request.methodToken() != null && request.methodToken().startsWith("timeout_")) {
            ChargeStore.Charge refunded = charges.refund(psp, request.paymentId()).orElse(charge);
            log.warn("psp={} payment={} forced refund timeout after refunding {}", psp, request.paymentId(), refunded.refundRef());
            sleep(properties.timeoutDelayMs());
            return refundSuccess(refunded);
        }

        String forced = forcedOutcome(request.methodToken());
        ThreadLocalRandom random = ThreadLocalRandom.current();

        if (forced == null && random.nextDouble() < config.timeoutRate()) {
            ChargeStore.Charge refunded = charges.refund(psp, request.paymentId()).orElse(charge);
            log.warn("psp={} payment={} simulating refund timeout after refunding {}", psp, request.paymentId(), refunded.refundRef());
            sleep(properties.timeoutDelayMs());
            return refundSuccess(refunded);
        }

        String outcome = forced;
        if (outcome == null && random.nextDouble() < config.failureRate()) {
            outcome = randomFailure(random);
        }

        if (outcome != null) {
            sleep(config.latencyMs());
            if ("TECHNICAL".equals(outcome)) {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(Map.of("status", "ERROR", "errorClass", "TECHNICAL"));
            }
            return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                    .body(Map.of("status", "DECLINED", "errorClass", outcome));
        }

        ChargeStore.Charge refunded = charges.refund(psp, request.paymentId()).orElse(charge);
        sleep(config.latencyMs());
        return refundSuccess(refunded);
    }

    @GetMapping("/payments/{paymentId}")
    public ResponseEntity<Map<String, Object>> status(@PathVariable String psp, @PathVariable String paymentId) {
        chaos.requireKnown(psp);
        if (chaos.get(psp).down()) {
            return down();
        }
        return ResponseEntity.ok(charges.find(psp, paymentId)
                .<Map<String, Object>>map(charge -> {
                    Map<String, Object> body = new java.util.LinkedHashMap<>();
                    body.put("charged", true);
                    body.put("pspRef", charge.pspRef());
                    body.put("paymentId", charge.paymentId());
                    body.put("refunded", charge.refunded());
                    if (charge.refundRef() != null) {
                        body.put("refundRef", charge.refundRef());
                    }
                    return body;
                })
                .orElseGet(() -> Map.of("charged", false, "refunded", false, "paymentId", paymentId)));
    }

    @GetMapping("/settlements")
    public ResponseEntity<Map<String, Object>> settlements(@PathVariable String psp) {
        chaos.requireKnown(psp);
        if (chaos.get(psp).down()) {
            return down();
        }
        List<ChargeStore.Charge> records = charges.allForPsp(psp);
        return ResponseEntity.ok(Map.of("psp", psp, "settlements", records));
    }

    private static ResponseEntity<Map<String, Object>> down() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("status", "ERROR", "errorClass", "TECHNICAL", "reason", "PSP_DOWN"));
    }

    private static ResponseEntity<Map<String, Object>> success(ChargeStore.Charge charge) {
        return ResponseEntity.ok(Map.of(
                "status", "CAPTURED",
                "pspRef", charge.pspRef(),
                "charged", true));
    }

    private static ResponseEntity<Map<String, Object>> refundSuccess(ChargeStore.Charge charge) {
        return ResponseEntity.ok(Map.of(
                "status", "REFUNDED",
                "pspRef", charge.pspRef(),
                "refundRef", charge.refundRef(),
                "refunded", true));
    }

    private static String forcedOutcome(String token) {
        if (token == null) {
            return null;
        }
        if (token.startsWith("hard_")) {
            return "HARD_DECLINE";
        }
        if (token.startsWith("soft_")) {
            return "SOFT_DECLINE";
        }
        if (token.startsWith("tech_")) {
            return "TECHNICAL";
        }
        return null;
    }

    private static String randomFailure(ThreadLocalRandom random) {
        double roll = random.nextDouble();
        if (roll < 0.5) {
            return "TECHNICAL";
        }
        if (roll < 0.75) {
            return "SOFT_DECLINE";
        }
        return "HARD_DECLINE";
    }

    private static void validate(AuthorizeRequest request) {
        if (request.paymentId() == null || request.paymentId().isBlank()) {
            throw new IllegalArgumentException("paymentId is required");
        }
        if (request.amountMinor() <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
        if (request.currency() == null || request.currency().length() != 3) {
            throw new IllegalArgumentException("currency must be a 3-letter code");
        }
    }

    private static void validateRefund(RefundRequest request) {
        if (request.paymentId() == null || request.paymentId().isBlank()) {
            throw new IllegalArgumentException("paymentId is required");
        }
        if (request.amountMinor() <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
    }

    private static void sleep(long millis) throws InterruptedException {
        if (millis > 0) {
            Thread.sleep(millis);
        }
    }
}
