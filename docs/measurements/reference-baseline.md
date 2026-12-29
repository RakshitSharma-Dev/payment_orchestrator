# Load + chaos measurement

> Historical run (2026-11-19). Current measurements are in `docs/MEASUREMENTS.md`.

- **Generated:** 2026-11-19T19:42:19+00:00
- **Label:** local WSL baseline
- **Command:** `loadtest/measure.py --base-url http://localhost:18080 --simulator-url http://localhost:18081 --k6 /tmp/opencode/tools/k6 --rate 50 --duration 60s --no-chaos --label 'local WSL baseline'`
- **Environment:** Linux-6.18.33.2-microsoft-standard-WSL2-x86_64-with-glibc2.43, 6 CPU, Python 3.14.4
- **Scenario:** constant arrival rate, 50 req/s for 60s; baseline (no chaos)
- **Thresholds:** p95 < 500 ms, payment success > 95%, HTTP failure < 1%
- **Recovery:** not applicable

## Result

| Metric | Value |
|---|---|
| Throughput (X) | **50.0 req/s** |
| p95 latency (Y) | **30.8 ms** |
| Payment success (Z) | **99.50%** |
| HTTP failure rate | 0.00% |
| Payment failed rate | 0.50% |
| Total requests | 3001 |
| Breaker open after | not observed |
| Final breaker state | n/a |
| k6 exit code | 0 |
| Thresholds passed | yes |

## Resume line

> Sustained **50.0 req/s** at **30.8 ms p95**, and kept **99.50%** payment success with no chaos.

## Chaos state

- Before run: `{"psp":"psp-a","failureRate":0.02,"latencyMs":20,"timeoutRate":0.0,"down":false}`
- During run: `n/a`
- After recovery: `n/a`

## Notes

- Success means the create-payment response has `status=CAPTURED`.
- p95 is k6 `http_req_duration p(95)` for the whole scenario.
- The chaos window starts after the warmup and lasts until the k6 scenario ends.
- The breaker-open time is polled from the orchestrator's Prometheus endpoint.
- These numbers are from this exact run. Rerun on your hardware for your own numbers.
- Raw k6 summary: overwritten by the later chaos run; rerun with `--no-chaos` to reproduce.

Only replace X, Y and Z in a resume or README after checking this report and the raw summary.
