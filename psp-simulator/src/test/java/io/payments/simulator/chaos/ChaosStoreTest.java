package io.payments.simulator.chaos;

import io.payments.simulator.config.SimulatorProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChaosStoreTest {

    private ChaosStore store() {
        return new ChaosStore(new SimulatorProperties(
                List.of("psp-a", "psp-b", "psp-c"), 0.02, 20, 3000));
    }

    @Test
    void downModeIsMutableAndResettable() {
        ChaosStore store = store();

        assertThat(store.get("psp-a").down()).isFalse();

        store.update("psp-a", 0.0, 0L, 0.0, true);
        assertThat(store.get("psp-a").down()).isTrue();
        assertThat(store.get("psp-a").failureRate()).isZero();
        assertThat(store.get("psp-b").down()).isFalse();

        store.update("psp-a", null, null, null, false);
        assertThat(store.get("psp-a").down()).isFalse();

        store.update("psp-a", null, null, null, true);
        store.reset();
        assertThat(store.get("psp-a").down()).isFalse();
        assertThat(store.get("psp-a").failureRate()).isEqualTo(0.02);
        assertThat(store.get("psp-a").latencyMs()).isEqualTo(20);
    }
}
