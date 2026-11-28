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

from baseline import MIX_SIZES, generator_identity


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


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", type=Path, required=True)
    parser.add_argument("--topology", type=Path, required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--vus", type=int, choices=(20, 50, 100), required=True)
    parser.add_argument("--mix", choices=tuple(MIX_SIZES), required=True)
    parser.add_argument("--accounts", type=int, choices=(1, 20, 50), default=1)
    parser.add_argument("--account-inputs", type=Path)

    args = parser.parse_args()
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
    strict_guard = args.mix == "remaining-11" or args.accounts > 1
    for n in first["nodes"].values():
        assert n["up"] == 1 and n["poolPending"] == n["errors1m"] == 0 and n["poolMax"] == 10
        assert all(n[k] is not None and math.isfinite(n[k]) for k in ("started", "cpu", "poolTimeouts", "apiRps5m"))
        if strict_guard:
            assert n["cpu"] < 0.70 and n["up"] == 1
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
           "--ingress", "rolling", "--route-mix", args.mix]
    env = {**os.environ, "PATH": str(base) + ":" + os.environ["PATH"]}
    reason = None
    misses = 0
    with journal.open("x", buffering=1) as out, subprocess.Popen(cmd, env=env) as proc:
        try:
            point = first
            while proc.poll() is None:
                out.write(json.dumps(point) + "\n")
                try:
                    proc.wait(timeout=10)
                    break
                except subprocess.TimeoutExpired:
                    pass
                try:
                    point = snapshot(nodes)
                    for label, n in point["nodes"].items():
                        if strict_guard:
                            if n["poolPending"] is None or n["cpu"] is None or n["up"] != 1:
                                reason = f"{label}: missing guard metric"
                            elif n["poolPending"] > 0 or n["cpu"] >= 0.85:
                                reason = f"{label}: DB connection waiting or Spring CPU at least 85%"
                        if n["started"] is not None and n["started"] != first["nodes"][label]["started"]:
                            reason = "Spring restart"
                        if n["poolTimeouts"] is not None and n["poolTimeouts"] > first["nodes"][label]["poolTimeouts"]:
                            reason = "DB connection acquisition timeout"
                        if n["errors1m"] and n["errors1m"] > 0:
                            reason = "public API server error"
                    misses = 0 if all(n["up"] == 1 for n in point["nodes"].values()) else misses + 1
                except (OSError, ValueError, KeyError):
                    misses += 1
                    point = {"unix": time.time(), "monitorUnavailable": True}
                if misses >= (1 if strict_guard else 2):
                    reason = "monitor unavailable"
                if reason:
                    out.write(json.dumps(point) + "\n")
                    break
        finally:
            if proc.poll() is None:
                proc.send_signal(signal.SIGTERM)
                proc.wait(timeout=30)
            guard.write_text(json.dumps({"reason":reason,"baselineExit":proc.returncode}))
    return proc.returncode or int(bool(reason))


if __name__ == "__main__":
    raise SystemExit(main())
