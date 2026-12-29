package io.payments.orchestrator.psp;

public sealed interface PspStatus {

    record Charged(String pspRef) implements PspStatus {
    }

    record NotCharged() implements PspStatus {
    }

    record Unknown(String detail) implements PspStatus {
    }
}
