package io.payments.orchestrator.service;

import io.payments.core.FailureReason;
import io.payments.orchestrator.config.AppProperties;
import io.payments.orchestrator.psp.AuthorizeRequest;
import io.payments.orchestrator.psp.PspGateway;
import io.payments.orchestrator.psp.PspResult;
import io.payments.orchestrator.psp.PspStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Imperative shell around the PSP calls. Retry/failover policy:
 *
 * <ul>
 *   <li>TECHNICAL: retry on the next PSP (max 2 retries).</li>
 *   <li>SOFT_DECLINE: at most one retry on another PSP.</li>
 *   <li>HARD_DECLINE: never retry.</li>
 *   <li>TIMEOUT: ambiguous. Check status first. Retry only if confirmed not charged.
 *       If the status check is unknown, fail instead of risking a double charge.</li>
 * </ul>
 */
@Service
public class FailoverService {

    private final PspGateway gateway;
    private final AppProperties properties;
    private final Sleeper sleeper;

    @Autowired
    public FailoverService(PspGateway gateway, AppProperties properties) {
        this(gateway, properties, Thread::sleep);
    }

    public FailoverService(PspGateway gateway, AppProperties properties, Sleeper sleeper) {
        this.gateway = gateway;
        this.properties = properties;
        this.sleeper = sleeper;
    }

    public ExecutionResult execute(
            List<String> route,
            UUID paymentId,
            long amountMinor,
            String currency,
            String methodToken) {

        List<Attempt> attempts = new ArrayList<>();
        int maxAttempts = Math.min(route.size(), properties.psp().maxRetries() + 1);
        boolean softRetryUsed = false;
        String lastPsp = null;

        for (int i = 0; i < maxAttempts; i++) {
            if (i > 0) {
                backoff(i);
            }
            String psp = route.get(i);
            lastPsp = psp;

            long started = System.nanoTime();
            PspResult result = gateway.authorize(psp, new AuthorizeRequest(paymentId, amountMinor, currency, methodToken));
            long latencyMs = Math.max(0, (System.nanoTime() - started) / 1_000_000);

            switch (result) {
                case PspResult.Success success -> {
                    attempts.add(new Attempt(psp, AttemptOutcome.SUCCESS, null, latencyMs));
                    return ExecutionResult.success(psp, success.pspRef(), attempts);
                }
                case PspResult.Decline decline -> {
                    if (decline.reason() == FailureReason.HARD_DECLINE) {
                        attempts.add(new Attempt(psp, AttemptOutcome.FAILED, "HARD_DECLINE", latencyMs));
                        return ExecutionResult.failure(FailureReason.HARD_DECLINE, psp, null, attempts);
                    }
                    attempts.add(new Attempt(psp, AttemptOutcome.FAILED, "SOFT_DECLINE", latencyMs));
                    boolean canRetry = !softRetryUsed && i < maxAttempts - 1;
                    if (!canRetry) {
                        return ExecutionResult.failure(FailureReason.SOFT_DECLINE, psp, null, attempts);
                    }
                    softRetryUsed = true;
                }
                case PspResult.Technical technical -> {
                    attempts.add(new Attempt(psp, AttemptOutcome.ERROR, "TECHNICAL", latencyMs));
                    if (i == maxAttempts - 1) {
                        return ExecutionResult.failure(FailureReason.TECHNICAL, psp, null, attempts);
                    }
                }
                case PspResult.Timeout timeout -> {
                    PspStatus status = gateway.status(psp, paymentId);
                    switch (status) {
                        case PspStatus.Charged charged -> {
                            attempts.add(new Attempt(psp, AttemptOutcome.SUCCESS, "TIMEOUT_RECOVERED", latencyMs));
                            return ExecutionResult.success(psp, charged.pspRef(), attempts);
                        }
                        case PspStatus.NotCharged ignored -> {
                            attempts.add(new Attempt(psp, AttemptOutcome.ERROR, "TIMEOUT", latencyMs));
                            if (i == maxAttempts - 1) {
                                return ExecutionResult.failure(FailureReason.TECHNICAL, psp, null, attempts);
                            }
                        }
                        case PspStatus.Unknown unknown -> {
                            attempts.add(new Attempt(psp, AttemptOutcome.ERROR, "TIMEOUT", latencyMs));
                            return ExecutionResult.reconciliationRequired(psp, attempts);
                        }
                    }
                }
            }
        }

        return ExecutionResult.failure(FailureReason.TECHNICAL, lastPsp, null, attempts);
    }

    private void backoff(int attemptIndex) {
        long delay = 50L * (1L << (attemptIndex - 1));
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
