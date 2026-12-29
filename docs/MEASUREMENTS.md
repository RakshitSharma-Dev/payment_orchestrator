# Measurements

The numbers below are from real runs on this machine. They are a reference, not
a guarantee: rerun `loadtest/measure.py` on your own hardware and use your own
report. Never copy a number you did not measure.

## Compose verification (2026-11-29)

First run against the real Docker Compose stack: nginx, two orchestrator
instances, Postgres 16, Prometheus, Grafana and k6. All services and k6 ran on
the same host.

- Date: 2026-11-29T16:18:44Z (chaos) and 2026-11-29T16:17:35Z (baseline)
- Host: Windows 11 10.0.26300, AMD64, 18 vCPU
- Docker Desktop: 4.88.1, Engine 29.7.2
- Postgres: 16.16 (Compose)
- k6: v0.54.0 (Compose image)
- All services and k6 on the same machine: yes

Commands:

```bash
python loadtest/measure.py --docker \
  --no-chaos \
  --label "compose baseline (Postgres 16)"

python loadtest/measure.py --docker \
  --label "compose chaos (Postgres 16)"
```

Chaos result (`psp-a` fully down after the warmup):

- Total requests: 3001
- Throughput: 50.0 req/s
- p95: 50.9 ms, p99: 111.8 ms
- HTTP failure rate: 0.00%
- Payment success: 99.53%
- Payment failed: 0.47%
- Breaker: closed initially, opened after 26.3 s, final state 2 (open)
- k6 thresholds: passed

Baseline result (`--no-chaos`):

- Total requests: 3001
- Throughput: 50.0 req/s
- p95: 53.3 ms, p99: 114.0 ms
- HTTP failure rate: 0.00%
- Payment success: 99.40%
- Payment failed: 0.60%
- Breaker: closed initially
- k6 thresholds: passed

Current resume line:

> Built a payment orchestrator in Java 21 with an immutable state machine,
> idempotent processing, double-entry ledger and a self-healing router.
> Sustained **50.0 req/s** at **50.9 ms p95**, and kept **99.53%** payment
> success with **psp-a fully down**.

Run data:

- `docs/measurements/compose-chaos.json` (chaos)
- `docs/measurements/compose-baseline.json` (baseline)

## Previous embedded-Postgres verification (2026-11-27)

Run against the current jars, including Thompson routing, EWMA anomaly
detection and webhook delivery. The default routing strategy remained
`SUCCESS_RATE`.

- Date: 2026-11-27T06:15:08Z (chaos) and 2026-11-27T06:14:00Z (baseline)
- Host: WSL2, 6 vCPU, x86_64
- OS: `Linux-6.18.33.2-microsoft-standard-WSL2-x86_64-with-glibc2.43`
- Java: Temurin 21.0.13.1+2, current local jars (Docker was unavailable)
- Postgres: embedded Postgres 14.10 (Compose uses Postgres 16)
- k6: v0.54.0
- All services and k6 on the same machine: yes

Commands:

```bash
python3 loadtest/measure.py \
  --base-url http://127.0.0.1:18080 \
  --simulator-url http://127.0.0.1:18081 \
  --k6 /tmp/opencode/tools/k6 \
  --rate 50 \
  --duration 60s \
  --warmup 10 \
  --label "post-extensions chaos"

python3 loadtest/measure.py \
  --base-url http://127.0.0.1:18080 \
  --simulator-url http://127.0.0.1:18081 \
  --k6 /tmp/opencode/tools/k6 \
  --rate 50 \
  --duration 60s \
  --no-chaos \
  --label "post-extensions baseline"
```

Chaos result (`psp-a` fully down after the warmup):

- Total requests: 3001
- Throughput: 50.0 req/s
- p95: 37.8 ms, p99: 104.3 ms, average: 33.6 ms
- HTTP failure rate: 0.00%
- Payment success: 99.33%
- Payment failed: 0.67%
- Breaker: closed initially, opened after 30.8 s, final state 2 (open)
- k6 thresholds: passed

Baseline result (`--no-chaos`):

- Total requests: 2999
- Throughput: 50.0 req/s
- p95: 44.1 ms, p99: 113.2 ms, average: 36.3 ms
- HTTP failure rate: 0.00%
- Payment success: 99.63%
- Payment failed: 0.37%
- Breaker: closed initially
- k6 thresholds: passed

Embedded-Postgres resume line:

> Built a payment orchestrator in Java 21 with an immutable state machine,
> idempotent processing, double-entry ledger and a self-healing router.
> Sustained **50.0 req/s** at **37.8 ms p95**, and kept **99.33%** payment
> success with **psp-a fully down**.

Embedded-Postgres run data:

- `loadtest/results/run-20261127T061508Z.json` (chaos)
- `loadtest/results/run-20261127T061400Z.json` (baseline)

## MVP-core reference (2026-11-25, pre-extensions)

Run after the ambiguous-outcome/reconciliation slice against the MVP-core jars.
This build predates the Thompson/anomaly/webhook extensions; it is retained for
comparison only.

- Date: 2026-11-25T04:35:10Z (chaos) and 2026-11-25T04:38:14Z (baseline)
- Host: WSL2, 6 vCPU, x86_64
- OS: `Linux-6.18.33.2-microsoft-standard-WSL2-x86_64-with-glibc2.43`
- Java: Temurin 21.0.13.1+2, local jars (Docker was unavailable)
- Postgres: embedded Postgres 14.10 (Compose uses Postgres 16)
- k6: v0.54.0
- All services and k6 on the same machine: yes

Commands:

```bash
python3 loadtest/measure.py \
  --base-url http://localhost:18080 \
  --simulator-url http://localhost:18081 \
  --k6 /tmp/opencode/tools/k6 \
  --rate 50 \
  --duration 60s \
  --warmup 10 \
  --label "post-reconciliation verification"

python3 loadtest/measure.py \
  --base-url http://localhost:18080 \
  --simulator-url http://localhost:18081 \
  --k6 /tmp/opencode/tools/k6 \
  --rate 50 \
  --duration 60s \
  --no-chaos \
  --label "final baseline"
```

Chaos result (`psp-a` fully down after the warmup):

- Total requests: 3001
- Throughput: 50.0 req/s
- p95: 38.3 ms, p99: 106.0 ms, average: 33.6 ms
- HTTP failure rate: 0.00%
- Payment success: 99.10%
- Payment failed: 0.90%
- Breaker: closed initially, opened after 29.2 s, final state 2 (open)
- k6 thresholds: passed

Baseline result (`--no-chaos`):

- Total requests: 3001
- Throughput: 50.0 req/s
- p95: 32.3 ms, p99: 102.0 ms, average: 30.5 ms
- HTTP failure rate: 0.00%
- Payment success: 99.57%
- Payment failed: 0.43%
- Breaker: closed initially
- k6 thresholds: passed

MVP-core resume line:

> Built a payment orchestrator in Java 21 with an immutable state machine,
> idempotent processing, double-entry ledger and a self-healing router.
> Sustained **50.0 req/s** at **38.3 ms p95**, and kept **99.10%** payment
> success with **psp-a fully down**.

MVP-core run data:

- `loadtest/results/run-20261125T043510Z.json` (chaos)
- `loadtest/results/run-20261125T043814Z.json` (baseline)

## Historical reference run (2026-11-20)

- Date: 2026-11-20T04:01:07Z
- Host: WSL2, 6 vCPU, x86_64
- RAM: not captured by the harness
- OS: `Linux-6.18.33.2-microsoft-standard-WSL2-x86_64-with-glibc2.43`
- Java: Temurin 21.0.13.1+2, local jars (Docker was unavailable)
- Postgres: embedded Postgres 14.10 (Compose uses Postgres 16)
- All services and k6 on the same machine: yes

Command:

```bash
python3 loadtest/measure.py \
  --base-url http://localhost:18080 \
  --simulator-url http://localhost:18081 \
  --k6 /tmp/opencode/tools/k6 \
  --rate 50 \
  --duration 60s \
  --warmup 10 \
  --label "local WSL reference"
```

Scenario: constant arrival rate, 50 req/s for 60s, 10s warmup, then `psp-a`
fully down (`down=true`, every authorize returns HTTP 503) for the rest of the
run.

### k6 summary

- Scenario rate: 50 req/s
- Total requests: 2999
- Throughput (`http_reqs` rate): 50.0 req/s
- p95 latency (`http_req_duration`): 39.0 ms
- p99 latency: 113.7 ms
- Average latency: 36.9 ms
- HTTP failure rate (`http_req_failed`): 0.00%
- Payment success (`payment_success`, status `CAPTURED`): 99.27%
- Payment failed (`payment_failed`, mostly hard declines): 0.73%
- k6 thresholds: passed

### Chaos summary

- Chaos before: `psp-a` healthy, failure rate 0.02, latency 20 ms
- Chaos during: `psp-a down=true`, failure rate 0, latency 0
- Time until `psp_circuit_breaker_state{psp="psp-a"} == 2`: 24.1 s
- Final breaker state: 2 (open)
- Chaos after: `psp-a` recovered, failure rate 0.02, latency 20 ms
- Notes: breaker-open time varies with random hard declines, traffic split and
  the 60s stats window.

### Baseline run

Command: same as above with `--no-chaos`.

- Throughput: 50.0 req/s
- p95: 30.8 ms
- p99: 99.7 ms
- Payment success: 99.50%
- HTTP failure: 0.00%
- Total requests: 3001

### Historical resume line

> Built a payment orchestrator in Java 21 with an immutable state machine,
> idempotent processing, double-entry ledger and a self-healing router.
> Sustained **50.0 req/s** at **39.0 ms p95**, and kept **99.27%** payment
> success with **psp-a fully down**.

Historical full reports:

- `docs/measurements/reference-chaos.md`
- `docs/measurements/reference-baseline.md`

## Your run

1. Start the stack:

   ```bash
   docker compose -f deploy/docker-compose.yml up --build
   ```

2. Run the measurement from another terminal:

   ```bash
   python3 loadtest/measure.py --docker
   ```

   For a local stack, pass `--base-url` and `--simulator-url` instead.

3. Fill in:

   - Date:
   - CPU / RAM / OS:
   - Docker version:
   - Command:
   - Throughput (`http_reqs` rate):
   - p95 (`http_req_duration`):
   - Payment success (`payment_success`):
   - HTTP failure (`http_req_failed`):
   - Breaker open after:
   - Raw k6 summary path:

4. Copy the resume line from `loadtest/results/latest.md` only after checking the
   raw summary.

## Notes

- `payment_success` is stricter than `http_req_failed`: the orchestrator can
  return HTTP 201 with payment status `FAILED`.
- Hard declines are customer failures; they are excluded from PSP health and the
  router denominator.
- A fully-down PSP returns 503, which is a technical failure and is retried on
  another PSP.
- The breaker-open time is measured from the orchestrator's
  `/actuator/prometheus` endpoint.
- Rerunning on the same orchestrator does not reset its in-memory breaker.
  Restart it for a clean breaker-open number; the harness warns if it is
  already open or half-open.
