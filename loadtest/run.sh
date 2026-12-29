#!/usr/bin/env bash
set -euo pipefail

# Runs k6 from the compose loadtest profile against the running stack.
# Override rate/duration: RATE=100 DURATION=2m ./loadtest/run.sh
cd "$(dirname "$0")/../deploy"
mkdir -p ../loadtest/results
docker compose --profile loadtest run --rm -T \
  --user "$(id -u):$(id -g)" \
  -e BASE_URL=http://orchestrator-lb:8080 \
  -e API_KEY="${API_KEY:-key-a}" \
  -e RATE="${RATE:-50}" \
  -e DURATION="${DURATION:-60s}" \
  -e SUCCESS_THRESHOLD="${SUCCESS_THRESHOLD:-0.95}" \
  -e P95_MS="${P95_MS:-500}" \
  -e SUMMARY_PATH=/results/summary.json \
  k6
echo "k6 summary: loadtest/results/summary.json"
