package io.payments.orchestrator.api;

import io.payments.orchestrator.service.RouterService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Admin endpoint for the router. Lets you switch between SUCCESS_RATE and
 * THOMPSON without a restart, and inspect the current PSP stats snapshot.
 */
@RestController
@RequestMapping("/admin/router")
public class RouterAdminController {

    private final RouterService router;

    public RouterAdminController(RouterService router) {
        this.router = router;
    }

    /** Current strategy and a snapshot of per-PSP stats. */
    @GetMapping
    public ResponseEntity<Map<String, Object>> status() {
        var stats = router.snapshot().stream()
                .map(s -> Map.of(
                        "psp", s.psp(),
                        "attempts", s.attempts(),
                        "successes", s.successes(),
                        "failures", s.failures(),
                        "success_rate", String.format("%.4f", s.successRate()),
                        "p95_latency_ms", s.p95LatencyMs(),
                        "breaker", s.breaker().name()))
                .toList();

        return ResponseEntity.ok(Map.of(
                "strategy", router.activeStrategy(),
                "psps", stats));
    }

    /**
     * Switch routing strategy at runtime.
     *
     * <p>Example: {@code POST /admin/router?strategy=THOMPSON}
     */
    @PostMapping
    public ResponseEntity<Map<String, String>> setStrategy(
            @RequestParam String strategy) {

        String upper = strategy.toUpperCase();
        if (!upper.equals("SUCCESS_RATE") && !upper.equals("THOMPSON")) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "unknown strategy: " + strategy +
                            ". Allowed: SUCCESS_RATE, THOMPSON"));
        }
        router.setStrategy(upper);
        return ResponseEntity.ok(Map.of("strategy", router.activeStrategy()));
    }
}
