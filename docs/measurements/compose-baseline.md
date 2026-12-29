# Load + chaos measurement

- **Generated:** 2026-11-29T16:17:35+00:00
- **Label:** compose baseline (Postgres 16)
- **Command:** `'loadtest\measure.py' --docker --no-chaos --label 'compose baseline (Postgres 16)'`
- **Environment:** Windows-11-10.0.26300-SP0, 18 CPU, Python 3.13.0
- **Scenario:** constant arrival rate, 50 req/s for 60s; baseline (no chaos)
- **Thresholds:** p95 < 500 ms, payment success > 95%, HTTP failure < 1%
- **Recovery:** not applicable

## Result

| Metric | Value |
|---|---|
| Throughput (X) | **50.0 req/s** |
| p95 latency (Y) | **53.3 ms** |
| Payment success (Z) | **99.40%** |
| HTTP failure rate | 0.00% |
| Payment failed rate | 0.60% |
| Total requests | 3001 |
| Initial breaker state | 0 (closed) |
| Breaker open after | not observed |
| Final breaker state | n/a |
| k6 exit code | 0 |
| Thresholds passed | yes |

## Resume line

> Sustained **50.0 req/s** at **53.3 ms p95**, and kept **99.40%** payment success with no chaos.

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
- Raw k6 summary: `D:\C\payment_orchestrator\loadtest\results\summary.json`

Only replace X, Y and Z in a resume or README after checking this report and the raw summary.
