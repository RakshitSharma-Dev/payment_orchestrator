#!/usr/bin/env bash
set -euo pipefail

SIMULATOR_URL="${SIMULATOR_URL:-http://localhost:8081}"

usage() {
  echo "usage: $0 {fail|recover|timeout|show|reset} [psp]"
  exit 1
}

command="${1:-}"
psp="${2:-psp-a}"

case "$command" in
  fail)
    curl -sS -X POST "$SIMULATOR_URL/admin/chaos" \
      -H 'Content-Type: application/json' \
      -d "{\"psp\":\"$psp\",\"down\":true,\"failureRate\":0.0,\"timeoutRate\":0.0,\"latencyMs\":0}"
    echo
    ;;
  recover)
    curl -sS -X POST "$SIMULATOR_URL/admin/chaos" \
      -H 'Content-Type: application/json' \
      -d "{\"psp\":\"$psp\",\"down\":false,\"failureRate\":0.02,\"timeoutRate\":0.0,\"latencyMs\":20}"
    echo
    ;;
  timeout)
    curl -sS -X POST "$SIMULATOR_URL/admin/chaos" \
      -H 'Content-Type: application/json' \
      -d "{\"psp\":\"$psp\",\"down\":false,\"failureRate\":0.0,\"timeoutRate\":1.0,\"latencyMs\":20}"
    echo
    ;;
  show)
    curl -sS "$SIMULATOR_URL/admin/chaos"
    echo
    ;;
  reset)
    curl -sS -X POST "$SIMULATOR_URL/admin/reset"
    echo
    ;;
  *)
    usage
    ;;
esac
