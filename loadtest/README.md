# Load and chaos test

The load test has two jobs:

1. Sustain a constant arrival rate against the orchestrator.
2. Take one simulated PSP fully down in the middle of the run and measure the
   payment success rate while the router/failover recovers.

`payments.js` uses k6's `constant-arrival-rate` executor and a unique
`Idempotency-Key` per request, so it measures the normal create-payment path.
`measure.py` starts k6, waits for a warmup, calls `/admin/chaos` with
`{"down":true}` for the target PSP, waits for the scenario to finish, recovers
the PSP, and writes a report.

## One command

Start the stack first:

```bash
docker compose -f deploy/docker-compose.yml up --build
```

In another terminal, from the repo root:

```bash
python3 loadtest/measure.py --docker
```

Against a local stack (for example the jars on `:18080` and the simulator on
`:18081`):

```bash
python3 loadtest/measure.py \
  --base-url http://localhost:18080 \
  --simulator-url http://localhost:18081 \
  --k6 /path/to/k6
```

Defaults:

| Setting | Default |
|---|---|
| Arrival rate | 50 req/s |
| Duration | 60s |
| Warmup before chaos | 10s |
| PSP taken down | `psp-a` |
| Payment success threshold | 95% |
| p95 threshold | 500 ms |
| HTTP failure threshold | 1% |

The script resets simulator chaos before starting, so a previous failed run
does not poison the next one. It recovers the PSP in a `finally` block,
including on Ctrl-C. Use `--keep-down` if you want to inspect the down state
afterwards.

It does not reset the orchestrator's in-memory breaker. If a previous run left
`psp-a` open or half-open and you want a clean "breaker open after" number,
restart the orchestrator first (`docker compose restart orchestrator`). The
script prints a warning when it sees a non-closed breaker.

## Output

The script prints the measured line and writes:

- `loadtest/results/latest.md` - human-readable report
- `loadtest/results/latest.json` - machine-readable result
- `loadtest/results/summary.json` - raw k6 summary
- `loadtest/results/run-<timestamp>.json` - history

The report contains:

- X: `http_reqs` rate (req/s)
- Y: `http_req_duration p(95)` (ms)
- Z: `payment_success` rate (response status `CAPTURED`)
- HTTP failure rate and explicit payment failure rate
- initial/final breaker state and breaker-open time, polled from the orchestrator's Prometheus endpoint
- chaos state before/during/after
- exact command and environment

A non-zero exit means a k6 threshold failed or the run did not meet the
success/p95/HTTP-failure thresholds. The report is still written.

## Overrides

```bash
python3 loadtest/measure.py --rate 100 --duration 2m --warmup 15
python3 loadtest/measure.py --psp psp-b
python3 loadtest/measure.py --success-threshold 0.99 --p95-ms 300
python3 loadtest/measure.py --no-chaos       # baseline only
python3 loadtest/measure.py --keep-down      # leave psp-a down
python3 loadtest/measure.py --label "after router tuning"
```

Useful environment variables: `RATE`, `DURATION`, `WARMUP`, `PSP`, `BASE_URL`,
`API_KEY`, `SIMULATOR_URL`, `K6`, `DOCKER=1`, `SUCCESS_THRESHOLD`, `P95_MS`.

## Load-only mode

```bash
RATE=50 DURATION=60s ./loadtest/run.sh
```

This runs the k6 service from Compose and writes
`loadtest/results/summary.json`. It does not take a PSP down or generate the
Markdown report.

## Compose verification

Measured on 2026-11-29 on Windows 11, 18 vCPU, with Docker Desktop 4.88.1
(Engine 29.7.2). All services and k6 ran on the same host. This is the first
run against the real Compose stack: nginx, two orchestrators, Postgres 16.16.

| Metric | Value |
|---|---|
| Arrival rate | 50 req/s |
| Duration | 60s, 10s warmup, then `psp-a` fully down |
| Throughput | 50.0 req/s |
| p95 | 50.9 ms |
| p99 | 111.8 ms |
| Payment success | 99.53% |
| HTTP failure | 0.00% |
| Breaker open after | 26.3s |
| Total requests | 3001 |

Baseline run with `--no-chaos`: 50.0 req/s, 53.3 ms p95, 99.40% payment success.

Current run data: `docs/measurements/compose-chaos.json` (chaos) and
`docs/measurements/compose-baseline.json` (baseline).

## Historical reference runs

2026-11-27 embedded-Postgres run: 50.0 req/s, 37.8 ms p95, 99.33% payment
success with `psp-a` fully down; baseline 44.1 ms p95 at 99.63%. Breaker open
after 30.8s. Data: `loadtest/results/run-20261127T061508Z.json` and
`run-20261127T061400Z.json`.

2026-11-25 MVP-core run, before the extensions: 50.0 req/s, 38.3 ms p95, 99.10%
payment success with `psp-a` fully down; baseline 32.3 ms p95 at 99.57%.
Breaker open after 29.2s. Data: `run-20261125T043510Z.json` and
`run-20261125T043814Z.json`.

2026-11-20: 50.0 req/s, 39.0 ms p95, 99.27% payment success with `psp-a` fully
down; baseline 30.8 ms p95 at 99.50%. Breaker open after 24.1s.

Full historical reports are in `docs/measurements/reference-chaos.md` and
`docs/measurements/reference-baseline.md`.

## What to record

Only record numbers you actually measured. Keep:

- the exact `measure.py` command
- the environment (CPU, RAM, OS, Docker version, whether services share a host)
- the raw k6 summary
- the report from `loadtest/results/latest.md`

Do not edit the dashboard or the report to make the graph look better. The
point is the real recovery curve.
