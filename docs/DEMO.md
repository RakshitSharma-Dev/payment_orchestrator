# Demo walkthrough

A short script for a screen recording. Keep it under two minutes. Run every
command from the repo root.

## 1. Start the stack

```bash
docker compose -f deploy/docker-compose.yml up --build
```

Wait for the orchestrator health endpoint:

```bash
curl -s http://localhost:8080/actuator/health
```

Open Grafana at http://localhost:3000, dashboard "Payment Orchestrator".

## 2. Baseline traffic

```bash
RATE=50 DURATION=5m ./loadtest/run.sh
```

Point at the dashboard. Note the baseline success rate and the traffic split
across `psp-a`, `psp-b`, `psp-c`.

## 3. Live instance failover

In a second terminal, start a request loop:

```bash
while true; do
  curl -s -o /dev/null -w '%{http_code}\n' -X POST http://localhost:8080/payments \
    -H 'Authorization: key-a' \
    -H 'Content-Type: application/json' \
    -H "Idempotency-Key: failover-$RANDOM-$RANDOM" \
    -d '{"merchant_id":"merchant-a","amount_minor":100,"currency":"INR","method_token":"tok_visa"}'
  sleep 0.2
done
```

Now stop one orchestrator instance:

```bash
docker compose -f deploy/docker-compose.yml stop orchestrator-1
```

The loop keeps returning `201` as nginx sends traffic to `orchestrator-2`.
Bring the instance back:

```bash
docker compose -f deploy/docker-compose.yml start orchestrator-1
```

## 4. Take one PSP fully down

```bash
./deploy/chaos.sh fail psp-a
```

`fail` sets `down: true`; every authorize call to `psp-a` now returns HTTP 503.

Narrate while watching Grafana:

1. `psp-a` success rate collapses.
2. Attempts shift to the other two PSPs.
3. The breaker state for `psp-a` moves to 2 (open).
4. The overall success rate stays close to baseline.
5. The `Simulated chaos` panel shows `psp-a down = 1`.

## 5. Recover the PSP

```bash
./deploy/chaos.sh recover psp-a
```

Recovery restores the normal 2% random failure rate. After about 30 seconds the
breaker goes half-open. A few probes go through. If they succeed the breaker
closes and `psp-a` receives normal traffic again.

## 6. Show the timeout trap

```bash
curl -s -X POST http://localhost:8080/payments \
  -H 'Authorization: key-a' \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-timeout' \
  -d '{"merchant_id":"merchant-a","amount_minor":500,"currency":"INR","method_token":"timeout_demo"}' | jq
```

Show the single attempt with `error_class: TIMEOUT_RECOVERED` and status
`CAPTURED`. Explain that the status check prevented a second charge.

## 7. Show the ledger

```bash
docker compose -f deploy/docker-compose.yml exec -T postgres \
  psql -U payments -d payments < deploy/ledger-check.sql
```

The unbalanced query returns zero rows.

## 8. Stop

```bash
docker compose -f deploy/docker-compose.yml down
```

## One-command measurement

For a repeatable X/Y/Z measurement instead of a live demo, run this from the
repo root:

```bash
python3 loadtest/measure.py --docker
```

It takes `psp-a` down after a warmup, writes
`loadtest/results/latest.md`, and prints the measured throughput, p95 and
payment success rate. See `docs/MEASUREMENTS.md` for the reference run.
