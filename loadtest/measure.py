#!/usr/bin/env python3
"""Run a k6 load test, take one simulated PSP fully down, and write a measured report."""

from __future__ import annotations

import argparse
import json
import os
import platform
import re
import shlex
import shutil
import subprocess
import sys
import time
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "loadtest" / "results"
DURATION_PART = re.compile(r"(\d+(?:\.\d+)?)(ms|s|m|h)")


def env(name: str, default: str) -> str:
    value = os.environ.get(name)
    return default if value is None or value == "" else value


def parse_duration(value: str) -> float:
    text = str(value).strip()
    if text.isdigit():
        return float(text)
    total = 0.0
    position = 0
    for match in DURATION_PART.finditer(text):
        if match.start() != position:
            raise ValueError(f"invalid duration: {value}")
        amount = float(match.group(1))
        unit = match.group(2)
        total += amount * {"ms": 0.001, "s": 1, "m": 60, "h": 3600}[unit]
        position = match.end()
    if position != len(text) or total <= 0:
        raise ValueError(f"invalid duration: {value}")
    return total


def http_request(method: str, url: str, payload: dict | None = None, timeout: float = 5.0) -> bytes:
    data = None
    headers = {"Accept": "*/*"}
    if payload is not None:
        data = json.dumps(payload).encode("utf-8")
        headers["Content-Type"] = "application/json"
    request = urllib.request.Request(url, data=data, headers=headers, method=method)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.read()


def http_json(method: str, url: str, payload: dict | None = None, timeout: float = 5.0):
    body = http_request(method, url, payload, timeout)
    if not body:
        return None
    return json.loads(body.decode("utf-8"))


def http_text(url: str, timeout: float = 5.0) -> str:
    return http_request("GET", url, timeout=timeout).decode("utf-8")


def wait_for_health(name: str, base_url: str, timeout: float) -> None:
    url = base_url.rstrip("/") + "/actuator/health"
    deadline = time.monotonic() + timeout
    last_error = "not ready"
    while time.monotonic() < deadline:
        try:
            body = http_json("GET", url, timeout=2)
            if isinstance(body, dict) and body.get("status") == "UP":
                print(f"{name} is healthy")
                return
            last_error = f"unexpected health response: {body!r}"
        except Exception as exc:
            last_error = str(exc)
        time.sleep(1)
    raise RuntimeError(f"{name} is not healthy at {url}: {last_error}")


def reset_chaos(simulator_url: str) -> None:
    http_json("POST", simulator_url.rstrip("/") + "/admin/reset")


def update_chaos(simulator_url: str, psp: str, **fields) -> dict:
    return http_json(
        "POST",
        simulator_url.rstrip("/") + "/admin/chaos",
        {"psp": psp, **fields},
    )


def chaos_snapshot(simulator_url: str):
    return http_json("GET", simulator_url.rstrip("/") + "/admin/chaos")


def chaos_for(snapshot, psp: str):
    if isinstance(snapshot, dict):
        return snapshot.get(psp)
    return None


def breaker_state(base_url: str, psp: str):
    text = http_text(base_url.rstrip("/") + "/actuator/prometheus", timeout=2)
    for line in text.splitlines():
        if not line.startswith("psp_circuit_breaker_state{"):
            continue
        if f'psp="{psp}"' not in line:
            continue
        try:
            return float(line.rsplit(None, 1)[1])
        except (IndexError, ValueError):
            return None
    return None


def build_k6_command(args: argparse.Namespace, summary_for_k6: str) -> list[str]:
    if args.docker:
        if shutil.which("docker") is None:
            raise RuntimeError("docker was not found on PATH")
        uid = os.getuid() if hasattr(os, "getuid") else 1000
        gid = os.getgid() if hasattr(os, "getgid") else 1000
        return [
            "docker",
            "compose",
            "-f",
            str(Path(args.compose_file).resolve()),
            "--profile",
            "loadtest",
            "run",
            "--rm",
            "-T",
            "--user",
            f"{uid}:{gid}",
            "-e",
            "BASE_URL=http://orchestrator-lb:8080",
            "-e",
            f"API_KEY={args.api_key}",
            "-e",
            f"RATE={args.rate}",
            "-e",
            f"DURATION={args.duration}",
            "-e",
            f"SUCCESS_THRESHOLD={args.success_threshold}",
            "-e",
            f"P95_MS={args.p95_ms}",
            "-e",
            f"SUMMARY_PATH={summary_for_k6}",
            "k6",
        ]

    k6 = shutil.which(args.k6)
    if k6 is None:
        raise RuntimeError("k6 was not found; install k6 or rerun with --docker")
    return [
        k6,
        "run",
        "-e",
        f"BASE_URL={args.base_url}",
        "-e",
        f"API_KEY={args.api_key}",
        "-e",
        f"RATE={args.rate}",
        "-e",
        f"DURATION={args.duration}",
        "-e",
        f"SUCCESS_THRESHOLD={args.success_threshold}",
        "-e",
        f"P95_MS={args.p95_ms}",
        "-e",
        f"SUMMARY_PATH={summary_for_k6}",
        str(ROOT / "loadtest" / "payments.js"),
    ]


def metric_values(metrics: dict, name: str) -> dict:
    metric = metrics.get(name)
    if not isinstance(metric, dict):
        return {}
    values = metric.get("values")
    return values if isinstance(values, dict) else {}


def number(values: dict, key: str):
    value = values.get(key)
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    return float(value)


def fmt(value, digits: int, suffix: str = "") -> str:
    if value is None:
        return "n/a"
    return f"{value:.{digits}f}{suffix}"


def one_line(value) -> str:
    if value is None:
        return "n/a"
    return json.dumps(value, separators=(",", ":"))


def build_report(args, run: dict) -> str:
    k6 = run["k6"]
    breaker = run["breaker"]
    x = k6["throughput_rps"]
    y = k6["p95_ms"]
    z = k6["payment_success_rate"]
    z_percent = None if z is None else z * 100
    x_text = fmt(x, 1, " req/s")
    y_value_text = fmt(y, 1, " ms")
    y_text = fmt(y, 1, " ms p95")
    z_text = fmt(z_percent, 2, "%")
    chaos_phrase = "with no chaos" if args.no_chaos else f"with **{args.psp} fully down**"
    open_after = breaker.get("open_after_s")
    open_after_text = fmt(open_after, 1, " s") if open_after is not None else "not observed"
    passed = "yes" if run["passed"] else "no"
    scenario = "baseline (no chaos)" if args.no_chaos else f"{args.psp} fully down after {args.warmup:g}s warmup"
    if args.no_chaos:
        recovered = "not applicable"
    elif args.keep_down:
        recovered = "left down"
    else:
        recovered = "recovered after the run"
    final_state = breaker.get("final_state")
    if final_state is None:
        final_state_text = "n/a"
    else:
        final_state_text = {0: "0 (closed)", 1: "1 (half-open)", 2: "2 (open)"}.get(int(final_state), f"{final_state:g}")
    initial_state = breaker.get("initial_state")
    if initial_state is None:
        initial_state_text = "n/a"
    else:
        initial_state_text = {0: "0 (closed)", 1: "1 (half-open)", 2: "2 (open)"}.get(int(initial_state), f"{initial_state:g}")

    return f"""# Load + chaos measurement

- **Generated:** {run["generated_at"]}
- **Label:** {args.label or "n/a"}
- **Command:** `{run["command"]}`
- **Environment:** {run["environment"]["platform"]}, {run["environment"]["cpu_count"]} CPU, Python {run["environment"]["python"]}
- **Scenario:** constant arrival rate, {args.rate} req/s for {args.duration}; {scenario}
- **Thresholds:** p95 < {args.p95_ms:g} ms, payment success > {args.success_threshold * 100:g}%, HTTP failure < 1%
- **Recovery:** {recovered}

## Result

| Metric | Value |
|---|---|
| Throughput (X) | **{x_text}** |
| p95 latency (Y) | **{y_value_text}** |
| Payment success (Z) | **{z_text}** |
| HTTP failure rate | {fmt(k6["http_failure_rate"] * 100 if k6["http_failure_rate"] is not None else None, 2, "%")} |
| Payment failed rate | {fmt(k6["payment_failed_rate"] * 100 if k6["payment_failed_rate"] is not None else None, 2, "%")} |
| Total requests | {fmt(k6["total_requests"], 0)} |
| Initial breaker state | {initial_state_text} |
| Breaker open after | {open_after_text} |
| Final breaker state | {final_state_text} |
| k6 exit code | {k6["exit_code"]} |
| Thresholds passed | {passed} |

## Resume line

> Sustained **{x_text}** at **{y_text}**, and kept **{z_text}** payment success {chaos_phrase}.

## Chaos state

- Before run: `{one_line(run["chaos"]["before"])}`
- During run: `{one_line(run["chaos"]["during"])}`
- After recovery: `{one_line(run["chaos"]["after"])}`

## Notes

- Success means the create-payment response has `status=CAPTURED`.
- p95 is k6 `http_req_duration p(95)` for the whole scenario.
- The chaos window starts after the warmup and lasts until the k6 scenario ends.
- The breaker-open time is polled from the orchestrator's Prometheus endpoint.
- These numbers are from this exact run. Rerun on your hardware for your own numbers.
- Raw k6 summary: `{run["summary_path"]}`

Only replace X, Y and Z in a resume or README after checking this report and the raw summary.
"""


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rate", type=int, default=int(env("RATE", "50")))
    parser.add_argument("--duration", default=env("DURATION", "60s"))
    parser.add_argument("--warmup", type=float, default=float(env("WARMUP", "10")))
    parser.add_argument("--psp", default=env("PSP", "psp-a"))
    parser.add_argument("--base-url", default=env("BASE_URL", "http://localhost:8080"))
    parser.add_argument("--api-key", default=env("API_KEY", "key-a"))
    parser.add_argument("--simulator-url", default=env("SIMULATOR_URL", "http://localhost:8081"))
    parser.add_argument("--k6", default=env("K6", "k6"))
    parser.add_argument("--docker", action="store_true", default=env("DOCKER", "0") == "1")
    parser.add_argument("--compose-file", default=str(ROOT / "deploy" / "docker-compose.yml"))
    parser.add_argument("--summary", default=str(RESULTS / "summary.json"))
    parser.add_argument("--report", default=str(RESULTS / "latest.md"))
    parser.add_argument("--success-threshold", type=float, default=float(env("SUCCESS_THRESHOLD", "0.95")))
    parser.add_argument("--p95-ms", type=float, default=float(env("P95_MS", "500")))
    parser.add_argument("--health-timeout", type=float, default=60)
    parser.add_argument("--no-chaos", action="store_true")
    parser.add_argument("--keep-down", action="store_true")
    parser.add_argument("--label", default=env("LABEL", ""))
    args = parser.parse_args()
    if str(args.duration).isdigit():
        args.duration = f"{args.duration}s"
    return args


def main() -> int:
    args = parse_args()
    duration_seconds = parse_duration(args.duration)
    if not args.no_chaos and args.warmup >= duration_seconds:
        raise SystemExit("--warmup must be less than --duration")

    summary_path = Path(args.summary).expanduser().resolve()
    results_dir = summary_path.parent
    results_dir.mkdir(parents=True, exist_ok=True)
    report_path = Path(args.report).expanduser().resolve()
    report_path.parent.mkdir(parents=True, exist_ok=True)

    if args.docker:
        if results_dir != RESULTS.resolve():
            raise SystemExit(f"--summary must be inside {RESULTS} when using --docker")
        summary_for_k6 = "/results/" + summary_path.name
    else:
        summary_for_k6 = str(summary_path)

    command = build_k6_command(args, summary_for_k6)

    wait_for_health("orchestrator", args.base_url, args.health_timeout)
    wait_for_health("psp-simulator", args.simulator_url, args.health_timeout)
    reset_chaos(args.simulator_url)
    chaos_before = chaos_for(chaos_snapshot(args.simulator_url), args.psp)
    print(f"Chaos reset; {args.psp} state: {one_line(chaos_before)}")

    initial_breaker = None
    try:
        initial_breaker = breaker_state(args.base_url, args.psp)
        if initial_breaker in (1, 2):
            print(
                f"WARNING: {args.psp} breaker is already {int(initial_breaker)}; "
                "restart the orchestrator for a clean breaker-open measurement",
                file=sys.stderr,
            )
    except Exception:
        initial_breaker = None

    process = None
    chaos_started = None
    chaos_during = None
    chaos_after = None
    breaker_open_at = None
    k6_exit = None
    try:
        print("Starting k6: " + shlex.join(command))
        process = subprocess.Popen(command, cwd=str(ROOT))
        time.sleep(2)
        if process.poll() is not None:
            raise RuntimeError(f"k6 exited immediately with code {process.returncode}")

        if args.no_chaos:
            k6_exit = process.wait()
        else:
            time.sleep(max(0.0, args.warmup - 2.0))
            chaos_started = time.time()
            chaos_during = update_chaos(
                args.simulator_url,
                args.psp,
                down=True,
                failureRate=0.0,
                timeoutRate=0.0,
                latencyMs=0,
            )
            print(f"{args.psp} is fully down; measuring until k6 finishes")

            metrics_available = True
            while process.poll() is None:
                if breaker_open_at is None and metrics_available:
                    try:
                        state = breaker_state(args.base_url, args.psp)
                        if state is not None and state >= 2:
                            breaker_open_at = time.time()
                            print(f"{args.psp} breaker OPEN after {breaker_open_at - chaos_started:.1f}s")
                    except Exception:
                        metrics_available = False
                time.sleep(0.5)
            k6_exit = process.wait()
    finally:
        if process is not None and process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
        if chaos_started is not None and not args.keep_down:
            try:
                update_chaos(
                    args.simulator_url,
                    args.psp,
                    down=False,
                    failureRate=0.02,
                    timeoutRate=0.0,
                    latencyMs=20,
                )
                chaos_after = chaos_for(chaos_snapshot(args.simulator_url), args.psp)
                print(f"Recovered {args.psp}; state: {one_line(chaos_after)}")
            except Exception as exc:
                print(f"WARNING: could not recover {args.psp}: {exc}", file=sys.stderr)
        elif chaos_started is not None:
            print(f"Leaving {args.psp} down (--keep-down)", file=sys.stderr)

    if k6_exit is None:
        raise RuntimeError("k6 did not finish")
    if not summary_path.exists():
        raise RuntimeError(f"k6 summary not found: {summary_path}")

    summary = json.loads(summary_path.read_text(encoding="utf-8"))
    metrics = summary.get("metrics", {})
    http_reqs = metric_values(metrics, "http_reqs")
    duration = metric_values(metrics, "http_req_duration")
    http_failed = metric_values(metrics, "http_req_failed")
    success = metric_values(metrics, "payment_success")
    failed = metric_values(metrics, "payment_failed")
    checks = metric_values(metrics, "checks")

    x = number(http_reqs, "rate")
    y = number(duration, "p(95)")
    z = number(success, "rate")
    http_failure = number(http_failed, "rate")
    payment_failure = number(failed, "rate")
    total = number(http_reqs, "count")
    check_rate = number(checks, "rate")

    final_state = None
    if chaos_started is not None:
        try:
            final_state = breaker_state(args.base_url, args.psp)
        except Exception:
            final_state = None

    open_after = None
    if breaker_open_at is not None and chaos_started is not None:
        open_after = breaker_open_at - chaos_started

    success_ok = z is not None and z >= args.success_threshold
    latency_ok = y is not None and y <= args.p95_ms
    http_ok = http_failure is not None and http_failure < 0.01
    passed = k6_exit == 0 and success_ok and latency_ok and http_ok

    generated_at = datetime.now(timezone.utc).isoformat(timespec="seconds")
    run = {
        "generated_at": generated_at,
        "command": shlex.join(sys.argv),
        "label": args.label,
        "environment": {
            "platform": platform.platform(),
            "machine": platform.machine(),
            "cpu_count": os.cpu_count(),
            "python": sys.version.split()[0],
        },
        "scenario": {
            "rate": args.rate,
            "duration": args.duration,
            "warmup_s": args.warmup,
            "psp": args.psp,
            "chaos": not args.no_chaos,
            "success_threshold": args.success_threshold,
            "p95_threshold_ms": args.p95_ms,
        },
        "k6": {
            "exit_code": k6_exit,
            "throughput_rps": x,
            "p95_ms": y,
            "p99_ms": number(duration, "p(99)"),
            "avg_ms": number(duration, "avg"),
            "payment_success_rate": z,
            "payment_failed_rate": payment_failure,
            "http_failure_rate": http_failure,
            "check_rate": check_rate,
            "total_requests": total,
        },
        "breaker": {
            "initial_state": initial_breaker,
            "open_after_s": open_after,
            "final_state": final_state,
        },
        "chaos": {
            "before": chaos_before,
            "during": chaos_during,
            "after": chaos_after,
        },
        "passed": passed,
        "summary_path": str(summary_path),
    }

    markdown = build_report(args, run)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    (results_dir / f"run-{stamp}.json").write_text(json.dumps(run, indent=2) + "\n", encoding="utf-8")
    (results_dir / "latest.json").write_text(json.dumps(run, indent=2) + "\n", encoding="utf-8")
    report_path.write_text(markdown, encoding="utf-8")

    x_text = fmt(x, 1, " req/s")
    y_text = fmt(y, 1, " ms p95")
    z_text = fmt(None if z is None else z * 100, 2, "%")
    chaos_phrase = "with no chaos" if args.no_chaos else f"with {args.psp} fully down"
    print()
    print(f"Sustained {x_text} at {y_text} and {z_text} payment success {chaos_phrase}.")
    print(f"Report: {report_path}")
    print(f"Raw k6 summary: {summary_path}")
    if not passed:
        print("Thresholds were not met or k6 failed; inspect the report.", file=sys.stderr)
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
