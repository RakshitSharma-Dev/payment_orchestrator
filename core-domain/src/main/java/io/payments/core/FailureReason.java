package io.payments.core;

/**
 * PSP error taxonomy. Drives retry and failover decisions.
 */
public enum FailureReason {
    /** Timeout, 5xx, connection reset: retry on another PSP (after status check if ambiguous). */
    TECHNICAL,
    /** Issuer temporarily unavailable: one retry on another PSP. */
    SOFT_DECLINE,
    /** Insufficient funds, invalid token: final failure, never retry. */
    HARD_DECLINE,
    /** Authorized payment was explicitly voided. */
    VOIDED
}
