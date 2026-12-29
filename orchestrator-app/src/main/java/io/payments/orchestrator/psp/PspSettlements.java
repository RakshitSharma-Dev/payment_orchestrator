package io.payments.orchestrator.psp;

import java.util.List;

public sealed interface PspSettlements {

    record Available(String psp, List<SettlementRecord> records) implements PspSettlements {
        public Available {
            records = List.copyOf(records);
        }
    }

    record Unavailable(String psp, String detail) implements PspSettlements {
    }
}
