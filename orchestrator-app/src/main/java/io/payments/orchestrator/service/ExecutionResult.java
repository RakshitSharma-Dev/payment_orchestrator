package io.payments.orchestrator.service;

import io.payments.core.FailureReason;

import java.util.List;

public record ExecutionResult(
        boolean success,
        String psp,
        String pspRef,
        FailureReason failureReason,
        boolean reconcileRequired,
        List<Attempt> attempts) {

    public static ExecutionResult success(String psp, String pspRef, List<Attempt> attempts) {
        return new ExecutionResult(true, psp, pspRef, null, false, List.copyOf(attempts));
    }

    public static ExecutionResult failure(FailureReason reason, String psp, String pspRef, List<Attempt> attempts) {
        return new ExecutionResult(false, psp, pspRef, reason, false, List.copyOf(attempts));
    }

    /**
     * The PSP may have charged but the orchestrator could not confirm it. The
     * payment must be parked and resolved by reconciliation, never retried blindly.
     */
    public static ExecutionResult reconciliationRequired(String psp, List<Attempt> attempts) {
        return new ExecutionResult(false, psp, null, FailureReason.TECHNICAL, true, List.copyOf(attempts));
    }
}
