"""Export a shareable aggregate from one private load-test run."""
import argparse
from collections import Counter
import json
from pathlib import Path

from baseline import statistics

SUMMARY_KEYS = ("runId", "mode", "targetVUs", "targetRps", "accountCount", "routeMix",
                "coverageProblem", "complete", "checksPassed", "stopReason", "budget",
                "endedAtMs", "k6ExitCode", "k6HttpRequests", "preflightPasses")
MANIFEST_KEYS = ("sha256", "startedAtMs", "k6", "topology", "ingress", "region",
                 "generatorType", "trafficBefore", "creditBalance")
NODE_KEYS = ("up", "started", "cpu", "poolActive", "poolPending", "poolMax", "poolTimeouts",
             "heapUsedBytes", "gcSeconds", "apiRps5m", "errors1m")


def sanitized_observations(path):
    if not path:
        return []
    samples = []
    for line in path.read_text().splitlines():
        point = json.loads(line)
        nodes = point.get("nodes", {})
        if set(nodes) - {"S1", "S2"}:
            raise ValueError("Use stable node labels in the observations")
        samples.append({
            "unix": point["unix"], "monitorUnavailable": point.get("monitorUnavailable", False),
            "generatorAvailableMiB": point.get("generatorAvailableMiB"),
            "generatorCpuTicks": point.get("generatorCpuTicks"),
            "nodes": {node: {key: info.get(key) for key in NODE_KEYS} for node, info in nodes.items()},
        })
    return samples


def aggregate_phase(records, phase, summary, routes):
    starts = [e for e in records if e["event"] == "start"]
    ends = [e for e in records if e["event"] == "end"]
    if not starts:
        return {"startMs": None, "durationSeconds": 0, "maximumObservedVUs": None,
                "overall": statistics([], False), "routes": {}}
    start = min(e["started"] for e in starts) if phase == "preflight" else min(e["scenarioStartMs"] for e in starts)
    if phase == "measure" and summary.get("mode", "vu") == "vu":
        start += 120_000
    finish = max(max(e["started"] for e in starts), max((e["finished"] for e in ends), default=start))
    duration = summary.get("measureSeconds") if phase == "measure" and summary["complete"] else None
    duration = duration or (finish - start) / 1000
    stats = statistics(records, bool(duration), duration)
    first_failures = sorted([{"route": e["route"], "startOffsetMs": e["started"] - start,
                              "finishedOffsetMs": e["finished"] - start,
                              "activeVUs": e.get("activeVUs"), "errorCode": e["errorCode"], "status": e["status"]}
                             for e in ends if not e["ok"]], key=lambda e: e["startOffsetMs"])
    return {"startMs": start, "durationSeconds": round(duration, 3),
            "maximumObservedVUs": max((e.get("activeVUs", 0) for e in starts), default=0) or None,
            "overall": stats, "firstFailures": first_failures[:20],
            "failuresByRoute": dict(Counter(e["route"] for e in first_failures)),
            "routes": {name: statistics([e for e in records if e["route"] == name], bool(duration), duration)
                       for name in sorted(set(routes).intersection(e["route"] for e in starts))}}


def export(run, observations, guard):
    summary = json.loads((run / "summary.json").read_text())
    manifest = json.loads((run / "manifest.json").read_text())
    assert summary["runId"] == manifest["runId"] == run.name
    with (run / "events.ndjson").open() as source:
        events = [json.loads(line) for line in source]
    return {
        **{key: summary.get(key) for key in SUMMARY_KEYS},
        "experiment": {key: manifest.get(key) for key in MANIFEST_KEYS},
        "phases": {phase: aggregate_phase([e for e in events if e.get("phase") == phase], phase, summary, summary["routes"])
                   for phase in ("preflight", "warmup", "measure")},
        "guard": json.loads(guard.read_text()) if guard else None,
        "prometheusSamples": sanitized_observations(observations),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--run", type=Path, required=True)
    parser.add_argument("--observations", type=Path)
    parser.add_argument("--guard", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = export(args.run, args.observations, args.guard)
    with args.output.open("x") as out:
        json.dump(report, out, indent=2, ensure_ascii=False)
        out.write("\n")


if __name__ == "__main__":
    main()
