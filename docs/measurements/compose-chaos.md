# Load + chaos measurement

- **Generated:** 2026-11-29T16:18:44+00:00
- **Label:** compose chaos (Postgres 16)
- **Command:** `'loadtest\measure.py' --docker --label 'compose chaos (Postgres 16)'`
- **Environment:** Windows-11-10.0.26300-SP0, 18 CPU, Python 3.13.0
- **Scenario:** constant arrival rate, 50 req/s for 60s; psp-a fully down after 10s warmup
- **Thresholds:** p95 < 500 ms, payment success > 95%, HTTP failure < 1%
- **Recovery:** recovered after the run

## Result

| Metric | Value |
|---|---|
| Throughput (X) | **50.0 req/s** |
| p95 latency (Y) | **50.9 ms** |
| Payment success (Z) | **99.53%** |
| HTTP failure rate | 0.00% |
| Payment failed rate | 0.47% |
| Total requests | 3001 |
| Initial breaker state | 0 (closed) |
| Breaker open after | 26.3 s |
| Final breaker state | 2 (open) |
| k6 exit code | 0 |
| Thresholds passed | yes |

## Resume line

> Sustained **50.0 req/s** at **50.9 ms p95**, and kept **99.53%** payment success with **psp-a fully down**.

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
- Raw k6 summary: `D:\C\payment_orchestrator\loadtest\results\summary.json`

Only replace X, Y and Z in a resume or README after checking this report and the raw summary.
