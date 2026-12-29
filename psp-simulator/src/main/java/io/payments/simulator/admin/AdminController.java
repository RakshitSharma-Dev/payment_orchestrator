package io.payments.simulator.admin;

import io.payments.simulator.chaos.ChaosConfig;
import io.payments.simulator.chaos.ChaosStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Demo controls. Not authenticated on purpose: this is a simulator, never a real gateway.
 */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class);

    private final ChaosStore chaos;

    public AdminController(ChaosStore chaos) {
        this.chaos = chaos;
    }

    @PostMapping("/chaos")
    public ChaosConfig update(@RequestBody ChaosUpdateRequest request) {
        if (request.psp() == null || request.psp().isBlank()) {
            throw new IllegalArgumentException("psp is required");
        }
        ChaosConfig updated = chaos.update(request.psp(), request.failureRate(), request.latencyMs(), request.timeoutRate(), request.down());
        log.info("chaos updated: {}", updated);
        return updated;
    }

    @GetMapping("/chaos")
    public Map<String, ChaosConfig> snapshot() {
        return chaos.snapshot();
    }

    @PostMapping("/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reset() {
        chaos.reset();
        log.info("chaos reset to defaults");
    }
}
