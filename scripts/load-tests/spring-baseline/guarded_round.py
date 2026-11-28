"""Observe each serving Spring on the Seoul generator while running the original read mix."""
import argparse
import json
import math
import os
import signal
import subprocess
import sys
import time
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import urlopen

from baseline import FIXED_RATES, MIX_SIZES, generator_identity


def query(expression):
    url = "http://127.0.0.1:9090/api/v1/query?" + urlencode({"query": expression})
    with urlopen(url, timeout=3) as response:
        result = json.load(response)["data"]["result"]
    return {r["metric"]["instance"]: float(r["value"][1]) for r in result}


def snapshot(nodes):
    base = '{job="catchhole-backend"}'
    api = '{job="catchhole-backend",uri=~"/api/v[0-9]+/.*"}'
    errors = api[:-1] + ',status=~"5.."}'
    expressions = {
        "up": "up" + base, "started": "process_start_time_seconds" + base,
        "cpu": "process_cpu_usage" + base,
        "poolActive": "sum by(instance)(hikaricp_connections_active"+base+")",
        "poolPending": "sum by(instance)(hikaricp_connections_pending"+base+")",
        "poolMax": "sum by(instance)(hikaricp_connections_max"+base+")",
        "poolTimeouts": "sum by(instance)(hikaricp_connections_timeout_total"+base+")",
        "heapUsedBytes": 'sum by(instance)(jvm_memory_used_bytes{job="catchhole-backend",area="heap"})',
        "gcSeconds": "sum by(instance)(jvm_gc_pause_seconds_sum"+base+")",
        "apiRps5m": "sum by(instance)(rate(http_server_requests_seconds_count"+api+"[5m]))",
        "errors1m": "sum by(instance)(increase(http_server_requests_seconds_count"+errors+"[1m]))",
    }
    point = {"unix": time.time(), "nodes": {label: {} for label in nodes}}
    for metric, expr in expressions.items():
        vector = query(expr)
        for label, addr in nodes.items():
            point["nodes"][label][metric] = vector.get(addr, 0 if metric == "errors1m" else None)
    mem = Path("/proc/meminfo").read_text().splitlines()
    point["generatorAvailableMiB"] = int(next(v for v in mem if v.startswith("MemAvailable:")).split()[1]) // 1024
    point["generatorCpuTicks"] = list(map(int, Path("/proc/stat").read_text().splitlines()[0].split()[1:9]))
    return point


def health_failure(first, point):
    for label, node in point["nodes"].items():
        if node["up"] != 1 or any(node[key] is None for key in ("started", "cpu", "poolPending", "poolTimeouts")):
            return f"{label}: guard metric unavailable"
        if node["started"] != first["nodes"][label]["started"]:
            return f"{label}: Spring restart"
        if node["poolTimeouts"] > first["nodes"][label]["poolTimeouts"]:
            return f"{label}: DB connection acquisition timeout"
        if node["errors1m"] > 0:
            return f"{label}: public API server error"
        if node["poolPending"] > 0:
            return f"{label}: Hikari pending connections"
        if node["cpu"] >= 0.85:
            return f"{label}: Spring CPU at least 85%"
    return None


def measure_events(path):
    if not path.is_file():
        return []
    with path.open() as events:
        return [json.loads(line) for line in events if line.endswith("\n") and '"phase":"measure"' in line]


def stop_process(proc):
    proc.send_signal(signal.SIGTERM)
    try:
        proc.wait(timeout=25)
    except subprocess.TimeoutExpired:
        os.killpg(proc.pid, signal.SIGKILL)
        proc.wait(timeout=5)


def verify_simulated_stop(path, signal_name, reason, stopped, observed_before):
    events = measure_events(path)
    starts = [e["started"] for e in events if e["event"] == "start"]
    last = max(starts, default=None)
    expected = "CPU at least 85%" if signal_name == "cpu" else "Hikari pending connections"
    return {
        "syntheticSignal": signal_name, "firstMeasurementObservedBeforeStop": observed_before,
        "stopSentAtMs": stopped, "lastStartedAtMs": last,
        "verified": bool(reason and expected in reason and stopped and observed_before and last is not None
                         and last <= stopped + 1000),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", type=Path, required=True)
    parser.add_argument("--topology", type=Path, required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--vus", type=int, choices=(20, 50, 100), default=20)
    parser.add_argument("--mode", choices=("vu", "fixed", "idle"), default="vu")
    parser.add_argument("--rate", type=int, choices=FIXED_RATES)
    parser.add_argument("--guard-check", choices=("cpu", "pool"))
    parser.add_argument("--mix", choices=tuple(MIX_SIZES), required=True)
    parser.add_argument("--accounts", type=int, choices=(1, 20, 50), default=1)
    parser.add_argument("--account-inputs", type=Path)

    args = parser.parse_args()
    if args.guard_check and (args.mode, args.rate) != ("fixed", 5):
        parser.error("Guard verification is restricted to 5 RPS")
    if (args.mode == "fixed") != (args.rate in FIXED_RATES):
        parser.error("Specify one approved rate with the fixed mode")
    if args.accounts != 1 and (args.accounts != args.vus or args.account_inputs is None):
        parser.error("Provide one independent account and work for each VU")
    if args.accounts == 1 and args.account_inputs is not None:
        parser.error("Independent-account inputs require --accounts")
    os.umask(0o077)
    base = args.base.resolve()
    inputs = base / "inputs"
    account_inputs = args.account_inputs.resolve() if args.account_inputs is not None else inputs
    m = json.loads((base / "manifest.preparation.json").read_text())
    config = json.loads(args.topology.read_text())
    nodes = config["prometheusInstances"]
    assert set(nodes) in ({"S1"}, {"S1", "S2"}) and len(set(nodes.values())) == len(nodes)
    assert generator_identity()["instanceId"] == m["generatorId"]
    first = snapshot(nodes)
    for n in first["nodes"].values():
        assert n["up"] == 1 and n["poolPending"] == n["errors1m"] == 0 and n["poolMax"] == 10
        assert all(n[k] is not None and math.isfinite(n[k]) for k in ("started", "cpu", "poolTimeouts", "apiRps5m"))
        assert n["cpu"] < 0.70
    metadata = inputs / (args.name + ".manifest.json")
    m.update(aiTokenAccountInitialized=True, creditBalance=config["creditBalance"],
             topology=config["topology"], targetNodes=list(nodes), redisVersion="7.4.10",
             trafficBefore={"rps5m":sum(n["apiRps5m"] for n in first["nodes"].values()), "windowEndUnix": first["unix"]},
             metricsWindow={"startUnix":first["unix"],"source":"Prometheus per serving node, CloudWatch"})
    metadata.write_text(json.dumps(m))
    result = base / "rolling-results"
    result.mkdir(mode=0o700, exist_ok=True)
    journal = result / (args.name + ".observations.ndjson")
    guard = result / (args.name + ".guard.json")
    cmd = [sys.executable, str(Path(__file__).with_name("baseline.py")), "--run-id", args.name,
           "--output", str(result), "--fixture", str(account_inputs/"fixture.json"), "--token", str(account_inputs/"access"),
           "--manifest", str(metadata), "--vus", str(args.vus), "--accounts", str(args.accounts),
           "--ingress", "rolling", "--route-mix", args.mix, "--mode", args.mode]
    if args.rate:
        cmd.extend(["--rate", str(args.rate)])
    env = {**os.environ, "PATH": str(base) + ":" + os.environ["PATH"]}
    reason = None
    stop_sent = None
    injected = False
    events = result / args.name / "events.ndjson"
    with journal.open("x", buffering=1) as out, subprocess.Popen(cmd, env=env, start_new_session=True) as proc:
        try:
            out.write(json.dumps(first) + "\n")
            while proc.poll() is None:
                try:
                    proc.wait(timeout=5)
                    break
                except subprocess.TimeoutExpired:
                    pass
                try:
                    point = snapshot(nodes)
                    reason = health_failure(first, point)
                except (OSError, ValueError, KeyError):
                    point = {"unix": time.time(), "monitorUnavailable": True}
                    reason = "monitor unavailable"
                out.write(json.dumps(point) + "\n")
                if not reason and args.guard_check and measure_events(events):
                    measured = {**point, "nodes": {k: dict(v) for k, v in point["nodes"].items()}}
                    probe = measured["nodes"]["S1"]
                    probe["cpu" if args.guard_check == "cpu" else "poolPending"] = 0.85 if args.guard_check == "cpu" else 1
                    reason = health_failure(first, measured)
                    injected = True
                if reason:
                    break
        finally:
            if proc.poll() is None:
                stop_sent = int(time.time() * 1000)
                stop_process(proc)
            output = {"reason":reason, "baselineExit":proc.returncode, "stopSentAtMs":stop_sent}
            if args.guard_check:
                output["verification"] = verify_simulated_stop(events, args.guard_check, reason, stop_sent, injected)
            guard.write_text(json.dumps(output))
    if args.guard_check:
        return 0 if output["verification"]["verified"] else 1
    return proc.returncode or int(bool(reason))


if __name__ == "__main__":
    raise SystemExit(main())
