# Load + chaos measurement

> Historical run (2026-11-20). Current measurements are in `docs/MEASUREMENTS.md`.

- **Generated:** 2026-11-20T04:01:07+00:00
- **Label:** local WSL reference
- **Command:** `loadtest/measure.py --base-url http://localhost:18080 --simulator-url http://localhost:18081 --k6 /tmp/opencode/tools/k6 --rate 50 --duration 60s --warmup 10 --label 'local WSL reference'`
- **Environment:** Linux-6.18.33.2-microsoft-standard-WSL2-x86_64-with-glibc2.43, 6 CPU, Python 3.14.4
- **Scenario:** constant arrival rate, 50 req/s for 60s; psp-a fully down after 10s warmup
- **Thresholds:** p95 < 500 ms, payment success > 95%, HTTP failure < 1%
- **Recovery:** recovered after the run

## Result

| Metric | Value |
|---|---|
| Throughput (X) | **50.0 req/s** |
| p95 latency (Y) | **39.0 ms** |
| Payment success (Z) | **99.27%** |
| HTTP failure rate | 0.00% |
| Payment failed rate | 0.73% |
| Total requests | 2999 |
| Breaker open after | 24.1 s |
| Final breaker state | 2 (open) |
| k6 exit code | 0 |
| Thresholds passed | yes |

## Resume line

> Sustained **50.0 req/s** at **39.0 ms p95**, and kept **99.27%** payment success with **psp-a fully down**.

## Chaos state

- Before run: `{"psp":"psp-a","failureRate":0.02,"latencyMs":20,"timeoutRate":0.0,"down":false}`
- During run: `{"psp":"psp-a","failureRate":0.0,"latencyMs":0,"timeoutRate":0.0,"down":true}`
- After recovery: `{"psp":"psp-a","failureRate":0.02,"latencyMs":20,"timeoutRate":0.0,"down":false}`

## Notes

- Success means the create-payment response has `status=CAPTURED`.
- p95 is k6 `http_req_duration p(95)` for the whole scenario.
- The chaos window starts after the warmup and lasts until the k6 scenario ends.
- The breaker-open time is polled from the orchestrator's Prometheus endpoint.
- These numbers are from this exact run. Rerun on your hardware for your own numbers.
- Raw k6 summary: `/mnt/d/C/payment_orchestrator/loadtest/results/summary.json`

Only replace X, Y and Z in a resume or README after checking this report and the raw summary.
