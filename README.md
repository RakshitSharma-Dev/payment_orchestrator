# Payment Orchestrator with Self-Healing Router

A small payment gateway backend that accepts payments, routes them across three
simulated PSPs, and shifts traffic away from a PSP that breaks. Built with Java
21, Spring Boot, Postgres 16, Prometheus, Grafana and Docker Compose.

The point of the project is the failure story: kill or degrade one PSP live and
watch the router, circuit breaker and success-rate metrics recover without a
restart. `loadtest/measure.py` runs the whole test for you: k6 load, one PSP
fully down, breaker/failover, and a measured X/Y/Z report.

## Architecture

```
merchant client
      |
      v
nginx (round-robin, passive failover)
   |                         |
   v                         v
orchestrator-1          orchestrator-2
   |-- pure core-domain: state machine, ledger, routing decision
   |-- idempotency + payment orchestration
   |-- PSP HTTP client with retry/failover and timeout status checks
   |-- circuit breakers + sliding-window router
   |-- /actuator/prometheus
   |                         |
   +------------+------------+
                |
          Postgres 16 (payments, attempts, ledger, outbox, settings)
                |
          psp-simulator (3 fake PSPs with runtime chaos controls)

Prometheus scrapes both orchestrator instances -> Grafana
```

## Repo layout

```
core-domain/       pure Java: states, events, transition function, ledger, router
orchestrator-app/  Spring Boot shell: HTTP, Postgres, PSP client, metrics, wiring
psp-simulator/     fake PSPs + /admin/chaos controls
loadtest/          k6 script, one-command load+chaos harness, results
deploy/            docker-compose, Prometheus config, Grafana dashboard, chaos script
docs/              demo walkthrough, measurement template, reference runs
```

## Run it

Requirements: Docker with Compose v2.

```bash
docker compose -f deploy/docker-compose.yml up --build
```

| Service | URL |
|---|---|
| Orchestrator API (nginx LB) | http://localhost:8080 |
| PSP simulator + chaos admin | http://localhost:8081 |
| Prometheus | http://localhost:9090 |
| Grafana | http://localhost:3000 (admin/admin, anonymous access enabled) |

The API is served by nginx, which load-balances across two orchestrator
instances. Prometheus scrapes both, so Grafana still shows aggregate traffic
while per-instance breaker state remains visible.

To prove live failover, stop one instance while traffic is running:

```bash
docker compose -f deploy/docker-compose.yml stop orchestrator-1
# requests continue through orchestrator-2
docker compose -f deploy/docker-compose.yml start orchestrator-1
```

To wipe the database and start clean: `docker compose -f deploy/docker-compose.yml down -v`.

## Create a payment

```bash
curl -s -X POST http://localhost:8080/payments \
  -H 'Authorization: key-a' \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-1' \
  -d '{"merchant_id":"merchant-a","amount_minor":1999,"currency":"INR","method_token":"tok_visa"}' | jq
```

Response (abridged):

```json
{
  "id": "0f0f...",
  "merchant_id": "merchant-a",
  "amount_minor": 1999,
  "currency": "INR",
  "status": "CAPTURED",
  "psp": "psp-b",
  "psp_ref": "psp_...",
  "attempts": [
    { "psp": "psp-b", "outcome": "SUCCESS", "error_class": null, "latency_ms": 21 }
  ]
}
```

Useful calls:

```bash
# Get payment + attempts
curl -s http://localhost:8080/payments/<id> -H 'Authorization: key-a' | jq

# Refund (CAPTURED -> REFUNDED; ambiguous outcomes park as REFUND_PENDING)
curl -s -X POST http://localhost:8080/payments/<id>/refund -H 'Authorization: key-a' | jq

# Capture (payments are auto-captured in this MVP, but the endpoint exists)
curl -s -X POST http://localhost:8080/payments/<id>/capture -H 'Authorization: key-a' | jq
```

API keys are static for the demo: `key-a` -> `merchant-a`, `key-b` -> `merchant-b`.
`merchant_id` in the body must match the key. There is no real card data; method
tokens are opaque strings. Never send a PAN to this service.

## Chaos demo

Start a steady load first:

```bash
RATE=50 DURATION=3m ./loadtest/run.sh
```

In another terminal, take one PSP fully down:

```bash
./deploy/chaos.sh fail psp-a
```

`fail` sets `down: true`, so every authorize call to `psp-a` returns HTTP 503
until you recover it.

What to look for in Grafana:

- `psp-a` success rate drops to 0.
- Traffic shifts to `psp-b` and `psp-c`.
- The breaker gauge for `psp-a` goes to `2` (open) after the failure-rate
  threshold is crossed.
- Overall success rate stays close to baseline because failover works.
- The `Simulated chaos` panel shows `psp-a down = 1`.

Recover the PSP:

```bash
./deploy/chaos.sh recover psp-a
```

After the 30 second cool-down the breaker goes half-open, sends probes, and
closes if they succeed. The 5% exploration share also helps a recovered PSP get
noticed even before that.

Reset everything:

```bash
./deploy/chaos.sh reset
```

## Timeout trap demo

A timeout is ambiguous: the PSP may have charged the customer even though the
orchestrator never saw the response. The simulator supports a status endpoint
for exactly this case.

```bash
# method tokens starting with timeout_ force a charge followed by a delayed response
curl -s -X POST http://localhost:8080/payments \
  -H 'Authorization: key-a' \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: timeout-demo-1' \
  -d '{"merchant_id":"merchant-a","amount_minor":500,"currency":"INR","method_token":"timeout_demo"}' | jq
```

Expected result: the attempt is recorded as `SUCCESS` with
`error_class = TIMEOUT_RECOVERED`, there is exactly one PSP charge, and there is
exactly one balanced ledger pair. The orchestrator does **not** retry on another
PSP when the status check says the original attempt was charged. If the status
check itself is unknown, the payment is parked as `PENDING` and the
reconciliation worker resolves it later instead of risking a double charge.

Other deterministic token prefixes:

| Prefix | Outcome |
|---|---|
| `hard_...` | HARD_DECLINE, never retried |
| `soft_...` | SOFT_DECLINE, at most one retry on another PSP |
| `tech_...` | TECHNICAL failure, retried on the next PSP |
| `timeout_...` | charge + timeout; status check recovers it |

## Ambiguous outcomes and reconciliation

A timeout in the status check is itself ambiguous. Rather than guessing, the
orchestrator parks the payment and lets a scheduled worker ask the PSP again:

- `PENDING`: authorization timed out and the status check was unknown. No ledger
  entry exists yet.
- `REFUND_PENDING`: the refund call timed out or its status is unknown. No
  reversal has been written yet.
- Every 5 seconds `ReconciliationService` picks up to 50 parked payments older
  than 10 seconds and asks the PSP for the authoritative result.
- `PENDING` resolves to `CAPTURED` (ledger pair written) or `FAILED` (no ledger).
- `REFUND_PENDING` resolves to `REFUNDED` (reversal written) when the PSP
  confirms the refund, or goes back to `CAPTURED` if the PSP rejects it, so the
  merchant can retry.

Because the ledger is only touched after PSP confirmation, a parked payment can
never be unbacked. Tune with:

```yaml
app:
  reconciliation:
    enabled: true
    interval-ms: 5000
    min-age-seconds: 10
    batch-size: 50
```

Reconciliation outcomes increment `payments.reconciled{status=...}` and the
pending gauges show `payments.pending` and `payments.refund.pending`.

### Settlement audit

The periodic audit compares the local ledger with each PSP's settlement feed,
so a charge or refund that exists on only one side is visible instead of silent.

- Every 5 minutes `ReconciliationAuditService` fetches
  `GET /psp/{psp}/settlements` and compares per-payment capture/refund totals.
- Findings are stored in `reconciliation_audit_runs` and
  `reconciliation_discrepancies` (Flyway `V4`).
- Report status: `PASSED`, `DISCREPANCIES`, `PARTIAL` (some PSP feed
  unavailable) or `FAILED` (no feed available).
- Findings cover missing local payments, missing PSP settlements, capture and
  refund amount mismatches, missing refunds on either side, duplicate
  settlements, PSP mismatches, missing ledger pairs and unbalanced ledgers.
- Inspect the latest report or run one now:
  ```bash
  curl -s http://localhost:8080/admin/audit | jq
  curl -s -X POST http://localhost:8080/admin/audit | jq
  ```
  `POST` ignores the scheduled lease so it works on demand; it returns `409`
  only if another audit is already running.
- Metrics: `reconciliation.audit.discrepancies{type}`, plus
  `reconciliation.audit.last.discrepancies` and
  `reconciliation.audit.last.status` gauges.
- Configuration:
  ```yaml
  app:
    audit:
      enabled: true
      interval-ms: 300000
  ```

## Two-instance cluster behavior

The compose stack runs `orchestrator-1` and `orchestrator-2` behind nginx.
Both share one Postgres database, so the safety guarantees do not depend on a
single process:

- nginx round-robins requests and retries a failed upstream request on the
  other instance. Retrying `POST /payments` is safe because the idempotency key
  and unique database constraint still produce exactly one payment.
- Reconciliation, settlement audit and webhook dispatch are leader-elected
  with Postgres session advisory locks plus a `cluster_tasks` lease window
  (`ClusterLock`). The advisory lock prevents concurrent runs; the lease stops
  the other instance from repeating the same job immediately after the leader
  finishes. If the leader dies, its connection closes, the lock is released,
  and the other instance takes over after the lease expires.
- The active routing strategy is stored in `cluster_settings`, so
  `POST /admin/router?strategy=THOMPSON` applies to both instances.
- Breaker state and EWMA anomaly trackers are per instance, while routing stats
  come from the shared `payment_attempts` table. A PSP may be breaker-open on
  one instance and closed on the other for the cool-down window; that is safe
  because payments are idempotent and ambiguous outcomes are reconciled.
- Webhook delivery is at-least-once. A crash after the HTTP request but before
  the delivery row is marked delivered can cause a retry, which subscribers
  should handle by delivery ID.

## Load + chaos test

One command runs k6, waits 10 seconds, takes `psp-a` fully down, keeps the load
running, recovers the PSP, and writes a measured report:

From the repo root, with the stack already running in another terminal:

```bash
python3 loadtest/measure.py --docker
```

Against a local stack, point it at your ports:

```bash
python3 loadtest/measure.py \
  --base-url http://localhost:8080 \
  --simulator-url http://localhost:8081
```

Defaults: 50 req/s for 60s, 10s warmup, `psp-a` fully down, payment success
threshold 95%, p95 threshold 500ms. It writes `loadtest/results/latest.md`,
`latest.json` and the raw `summary.json`, and prints X/Y/Z.

Useful overrides:

```bash
python3 loadtest/measure.py --rate 100 --duration 2m --warmup 15 --psp psp-b
python3 loadtest/measure.py --no-chaos          # baseline only
python3 loadtest/measure.py --keep-down         # leave the PSP down
```

Load-only mode is still available:

```bash
RATE=50 DURATION=60s ./loadtest/run.sh
```

See `loadtest/README.md` for the full scenario and report fields.

## Measured numbers

> Current-tree verification on 2026-11-29 on Windows 11 with Docker Desktop
> 4.88.1 / Engine 29.7.2: 18 vCPU, all services and k6 on the same host. This
> run uses the real Compose stack (nginx, two orchestrators, Postgres 16.16).
> Rerun on your hardware for your own numbers. Do not quote numbers you did not
> measure.

| Metric | Value | How measured |
|---|---|---|
| Throughput | **50.0 req/s** | k6 constant-arrival-rate, `RATE=50`, `DURATION=60s` |
| p95 latency | **50.9 ms** | chaos run, k6 `http_req_duration p(95)` |
| p99 latency | **111.8 ms** | chaos run, k6 `http_req_duration p(99)` |
| Success rate, baseline | **99.40%** | `--no-chaos`; 53.3 ms p95 |
| Success rate, one PSP fully down | **99.53%** | `psp-a` returns 503 after the 10s warmup; 50.9 ms p95 |
| Time to breaker open | **26.3 s** | `psp_circuit_breaker_state{psp="psp-a"} == 2` |
| Hardware | Windows 11, 18 vCPU, Docker Desktop | all services + k6 on the same machine |

The measured resume line is:

> Sustained **50.0 req/s** at **50.9 ms p95**, and kept **99.53%** payment
> success with **psp-a fully down**.

Current run data: `docs/measurements/compose-chaos.json` (chaos) and
`docs/measurements/compose-baseline.json` (baseline); the human-readable reports
are next to them. The 2026-11-27 embedded-Postgres run is retained in
`loadtest/results/` and `docs/MEASUREMENTS.md` as a historical reference. Keep
the k6 script and the `measure.py` harness in the repo; interviewers ask how the
numbers were made.

## API

| Method | Path | Notes |
|---|---|---|
| POST | `/payments` | Requires `Authorization` and `Idempotency-Key` |
| GET | `/payments/{id}` | Payment + attempts |
| POST | `/payments/{id}/capture` | AUTHORIZED -> CAPTURED |
| POST | `/payments/{id}/refund` | CAPTURED -> REFUNDED; 409 if the PSP declines; may park as REFUND_PENDING |
| GET | `/admin/router` | Current routing strategy + per-PSP stats |
| POST | `/admin/router?strategy=THOMPSON` | Switch routing strategy at runtime |
| GET | `/admin/audit` | Latest settlement audit report |
| POST | `/admin/audit` | Run a settlement audit now |
| POST | `/webhooks` | Register a webhook URL for the authenticated merchant |
| GET | `/webhooks` | List the merchant's webhook subscriptions |
| DELETE | `/webhooks/{id}` | Delete one of the merchant's subscriptions |
| GET | `/actuator/health` | Orchestrator health |
| GET | `/actuator/prometheus` | Prometheus scrape endpoint |
| GET | `/psp/{psp}/settlements` | Simulator: settlement feed used by the audit |
| POST | `/admin/chaos` | Simulator: `{psp, down, failureRate, latencyMs, timeoutRate}` |
| GET | `/admin/chaos` | Simulator: current settings |
| POST | `/admin/reset` | Simulator: restore defaults |

`POST /payments` body:

```json
{
  "merchant_id": "merchant-a",
  "amount_minor": 1999,
  "currency": "INR",
  "method_token": "tok_opaque"
}
```

### Idempotency rules

- Same key + same body: original response, no new payment.
- Same key + different body: HTTP 422.
- Concurrent duplicates: the unique constraint on
  `(merchant_id, idempotency_key)` makes exactly one caller the winner. Losers
  poll briefly for the winner's result and return it.

## Domain model

```
Created   + AuthSucceeded -> Authorized
Created   + AuthFailed    -> Failed
Created   + OutcomeUnknown -> Pending
Pending   + AuthSucceeded -> Authorized
Pending   + AuthFailed    -> Failed
Authorized+ Captured      -> Captured
Authorized+ Voided        -> Failed
Captured  + Refunded      -> Refunded
Captured  + RefundOutcomeUnknown -> RefundPending
RefundPending + Refunded  -> Refunded
```

Everything else is rejected by the pure transition function. The core has no
Spring imports and no I/O.

PSP error taxonomy:

| Class | Meaning | Policy |
|---|---|---|
| TECHNICAL | timeout, 5xx, connection error | retry on another PSP |
| SOFT_DECLINE | issuer temporarily unavailable | one retry on another PSP |
| HARD_DECLINE | insufficient funds, invalid token | never retry |
| timeout | ambiguous | check status; retry only if confirmed not charged |

Money is always stored as integer minor units (paise/cents). Floating point is
never used for money.

### Double-entry ledger

Capture writes exactly two append-only lines:

- DEBIT `psp_settlement`
- CREDIT `merchant_payable`

Refund writes the reverse pair, but only after the PSP confirms the refund. An
ambiguous refund is parked as `REFUND_PENDING` and the reversal is written by
reconciliation once the PSP confirms it. A unique constraint on
`(payment_id, entry_kind, account, direction)` plus a guarded status update
makes double-writing a payment impossible. A database trigger rejects updates
and deletes on `ledger_entries`.

Check balances:

```bash
docker compose -f deploy/docker-compose.yml exec -T postgres \
  psql -U payments -d payments < deploy/ledger-check.sql
```

The first query must return zero rows.

## Router and self-healing

For each PSP, the router reads the last 100 attempts within 60 seconds. Hard
declines are excluded from the denominator because they are customer failures,
not PSP health.

- Rank eligible PSPs by success rate, then lower p95 latency.
- Exclude PSPs whose breaker is open.
- Send 5% exploration traffic to lower-ranked PSPs so a recovered PSP gets seen.
- Breaker opens when failure rate exceeds 50% over at least 20 attempts.
- After 30 seconds it goes half-open and allows 3 probes; all must succeed to
  close.
- TECHNICAL errors retry on the next PSP, max 2 retries, with exponential
  backoff. SOFT_DECLINE gets one retry. HARD_DECLINE never retries.

The route ordering is a pure function in `core-domain`:
`Router.order(stats, explorationRoll, explorationShare)`. The caller supplies
the random roll, so the decision is deterministic and easy to unit test.

## Experimental post-MVP extensions

These were added after the core MVP. They are implemented, covered by tests,
and included in the current-tree measurement below.

### Thompson sampling router

- Default remains `SUCCESS_RATE`; enable Thompson with
  `app.psp.routing-strategy: THOMPSON` or at runtime:
  ```bash
  curl -X POST 'http://localhost:8080/admin/router?strategy=THOMPSON'
  ```
- `GET /admin/router` shows the current strategy plus per-PSP successes,
  failures, p95 latency and breaker state.
- The router samples Beta(successes+1, failures+1) per eligible PSP, ranks the
  samples, and uses p95 latency as a tie-breaker. Open breakers are excluded,
  with the same all-open fallback as the success-rate router.
- Metric: `router.selected{psp,strategy}`.

### Anomaly detection

- `AnomalyDetector` samples each PSP's success rate every 10 seconds, maintains
  an EWMA and rolling sigma, and logs `[ANOMALY]` when the rate falls more than
  2.5 sigma below the previous baseline.
- Configuration:
  ```yaml
  app:
    anomaly:
      enabled: true
      check-interval-ms: 10000
      alpha: 0.3
      z-threshold: 2.5
  ```
- Metrics: `psp.anomaly.ewma`, `psp.anomaly.sigma`, `psp.anomaly.score`,
  `psp.anomaly.alerts.total` (tagged by PSP).
- This is alerting only; it does not open a circuit breaker.

### Webhooks

- Register a merchant-scoped endpoint:
  ```bash
  curl -s -X POST http://localhost:8080/webhooks \
    -H 'Authorization: key-a' \
    -H 'Content-Type: application/json' \
    -d '{"url":"https://example.test/hook","secret":"0123456789abcdef0123456789abcdef"}'
  ```
- `secret` is optional; when supplied it must be at least 32 hex characters
  (16 bytes). The hex value is decoded to bytes and used as the HMAC-SHA256 key
  for `X-Webhook-Signature: sha256=<hex>`. The create response returns the
  secret once; `GET /webhooks` omits it.
- Webhook endpoints require the same `Authorization` API key as payments; the
  filter scopes subscriptions to the authenticated merchant.
- Events: `payment.captured`, `payment.refunded`, `payment.failed`; events also
  fire when reconciliation resolves a parked payment or refund.
- Delivery uses a Postgres outbox. The worker polls up to 50 due deliveries
  every 5 seconds, retries up to 5 times with 30s-to-1h exponential back-off,
  and exposes `webhook.delivered` / `webhook.failed` counters.
- Configuration: `app.webhook.dispatch-interval-ms: 5000`.
- Limitations: single delivery worker, minimal JSON payload, no replay UI or
  dead-letter console, and one subscription per `(merchant, url)`.

## Tests

```bash
mvn test
```

- `core-domain`: state machine matrix, illegal transitions, ledger balance,
  jqwik property tests for random event sequences and random amounts, and
  success-rate/Thompson routing.
- `orchestrator-app`: failover policy tests (technical, soft, hard, timeout
  charged / not charged / unknown), breaker state tests, EWMA anomaly tests,
  API-key filter tests, webhook signing/delivery/controller tests,
  settlement-audit pass/mismatch/partial-feed tests, cluster-lock election and
  shared routing-strategy tests.
- `psp-simulator`: chaos store test, refund idempotency (repeating a refund
  returns the same refund reference), and settlement-feed scoping.
- Testcontainers Postgres tests (Postgres 16): 100 concurrent requests with one
  idempotency key produce one payment and one balanced ledger pair; timeout
  recovery produces one charge; hard declines write no ledger entries; refunds
  reverse the ledger and every payment still balances; ambiguous authorizations
  and refunds park and are resolved by reconciliation.
- An embedded-Postgres smoke test runs the same critical flows without Docker:
  Flyway migration, 100-way concurrent idempotency, timeout recovery, refund
  reversal, ambiguous-outcome reconciliation and the unbalanced-ledger query.

The Testcontainers tests are annotated `disabledWithoutDocker = true`, so they
skip cleanly on a machine without Docker. The embedded-Postgres test always
runs, which means `mvn test` verifies the SQL and ledger rules even on a laptop
without Docker. Run with Docker available to also exercise Postgres 16.

## Acceptance checklist

- [x] Pure core state machine with no framework code
- [x] Idempotent creation using a Postgres unique constraint
- [x] Double-entry ledger written in the same transaction as the status change
- [x] 3 PSP simulators with runtime failure/latency/timeout chaos
- [x] Error taxonomy, retry/failover, timeout status check
- [x] Success-rate router with exploration and circuit breakers
- [x] Prometheus metrics + provisioned Grafana dashboard
- [x] Docker Compose stack + k6 load test
- [x] True one-PSP-down chaos mode (503 for every authorize)
- [x] Measured throughput/p95/success-rate numbers (current-tree reference run; rerun on your hardware)
- [x] Thompson routing, EWMA anomaly alerts and webhook outbox (included in the current-tree run)
- [x] Periodic settlement audit with persisted discrepancy reports
- [x] Two-instance deploy behind nginx with leader-elected background workers

## Post-MVP status

1. [x] Thompson sampling / weighted bandit routing, benchmarked against this
   router. Implemented; runtime switch at `/admin/router`.
2. [x] Anomaly detection on success rate (EWMA or z-score) with alerts.
   Implemented; metrics and `[ANOMALY]` logs.
3. [x] Webhook delivery with retries. Implemented with a Postgres outbox.
4. [x] Reconciliation audit job comparing every ledger entry against PSP
   settlement records. Implemented as a scheduled audit with persisted
   discrepancy reports and `/admin/audit`.
5. [x] Two-instance deploy with live failover. Implemented with nginx,
   Postgres advisory locks and lease windows for scheduled work, and shared
   routing settings.

## Notes and limitations

- The demo runs two orchestrator instances behind nginx. Reconciliation,
  settlement audit and webhook dispatch are leader-elected with Postgres
  advisory locks plus per-job lease windows. Breaker state and EWMA trackers
  are per instance; routing stats come from Postgres, and idempotency plus
  reconciliation keep per-instance breaker differences safe.
- The settlement audit reads a full snapshot from each PSP on every run; the
  demo simulator's feed is in-memory, so it resets with the simulator.
- The simulator is deliberately unauthenticated. It is a demo tool, not a real
  PSP.
- No real card data is accepted, stored or logged. Method tokens are opaque.
- The capture endpoint exists for the domain model, but the MVP auto-captures
  successful authorizations so a payment finishes in one synchronous call.
