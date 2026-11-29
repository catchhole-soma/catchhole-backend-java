"""Run one 20, 50, or 100 VU baseline round on the designated Seoul EC2 generator."""
import argparse
import hashlib
import json
import math
import os
import re
import shutil
import signal
import subprocess
import sys
import time
from collections import Counter
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, Request, build_opener

ROOT = Path(__file__).resolve().parent
REGION = "ap-northeast-2"
MEASURE_SECONDS = 600
FIXED_SECONDS = 300
FIXED_RATES = (5, 10, 15, 20, 30)
IDLE_REPEATS = 30
REMAINING_ROUTES = frozenset(("job_progress", "world_progress", "token_usage", "payment_access",
                              "world_candidates", "batches", "episodes", "characters", "job",
                              "work", "world_setting"))
MIX_SIZES = {"all": 18, "without-relationships": 16, "remaining-11": len(REMAINING_ROUTES)}
REQUIRED_MANIFEST = ("apiDigest", "workerDigest", "apiType", "jvmHeap", "hikariMax",
                     "rdsClass", "redisVersion", "trafficBefore", "metricsWindow", "creditBalance")


def new_directory(root, run_id):
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,47}", run_id):
        raise ValueError("Invalid run ID")
    directory = root / run_id
    directory.mkdir(parents=True, mode=0o700, exist_ok=False)
    return directory


def generator_identity():
    opener = build_opener(ProxyHandler({}))
    base = "http://169.254.169.254/latest/"
    token_request = Request(base + "api/token", method="PUT",
                            headers={"X-aws-ec2-metadata-token-ttl-seconds": "30"})
    with opener.open(token_request, timeout=2) as reply:
        token = reply.read().decode()
    identity = Request(base + "dynamic/instance-identity/document",
                       headers={"X-aws-ec2-metadata-token": token})
    with opener.open(identity, timeout=2) as reply:
        return json.load(reply)


def failure_streak(previous, event):
    status = event["status"]
    return previous + 1 if status == 0 or 500 <= status < 600 else 0


def percentile(values, q):
    if not values:
        return None
    offset = (len(values) - 1) * q
    lo, hi = math.floor(offset), math.ceil(offset)
    return round(values[lo] + (values[hi] - values[lo]) * (offset - lo), 3)


def coverage_problem(records, routes, finish, account_count=1, target_vus=20, route_mix="all"):
    expected_routes = MIX_SIZES[route_mix]
    if route_mix == "remaining-11" and set(routes) != REMAINING_ROUTES:
        return "unexpected_supplemental_route"
    if route_mix == "without-relationships" and {"relationship_candidates", "family_tree"}.intersection(routes):
        return "unexpected_relationship_route"
    if len(routes) != expected_routes or len(set(routes)) != expected_routes or not finish:
        return "missing_k6_completion"
    starts = [e for e in records if e["event"] == "start"]
    ends = [e for e in records if e["event"] == "end"]
    def request_key(e):
        return (e["phase"], e["route"], e["vu"], e["iteration"], e.get("accountSlot", 1))
    start_keys = {request_key(e) for e in starts}
    end_keys = {request_key(e) for e in ends}
    if (finish["httpRequests"] != len(starts) or len(start_keys) != len(starts) or
            len(ends) != len(end_keys) or start_keys != end_keys):
        return "unmatched_k6_request_counts"
    preflight = [e for e in ends if e["phase"] == "preflight" and e["ok"]]
    slots = range(1, account_count + 1)
    expected = {(slot, route) for slot in slots for route in routes}
    if len(preflight) != len(expected) or {(e.get("accountSlot", 1), e["route"]) for e in preflight} != expected:
        return "incomplete_preflight"
    measured = [e for e in starts if e["phase"] == "measure"]
    if {e["route"] for e in measured} != set(routes):
        return "incomplete_route_coverage"
    origins = {e["scenarioStartMs"] for e in measured}
    if len(origins) != 1 or any(e["activeVUs"] != target_vus for e in measured):
        return f"incomplete_{target_vus}vu_window"
    measure_start = origins.pop() + 120_000
    minutes = {(e["started"] - measure_start) // 60_000 for e in measured}
    if minutes != set(range(10)) or finish["finished"] < measure_start + MEASURE_SECONDS * 1000:
        return "incomplete_600s_window"
    if account_count > 1:
        if any(e.get("accountSlot") != e["vu"] or e["vu"] not in slots for e in measured):
            return "incorrect_vu_account"
        slot_minutes = {(e["vu"], (e["started"] - measure_start) // 60_000) for e in measured}
        if len(slot_minutes) != account_count * 10:
            return "incomplete_account_minutes"
    return None


def request_budget(mode, rate, routes, records, finish):
    """Keep traffic that never started distinct from missing responses to started attempts."""
    measured = [e for e in records if e["phase"] == "measure" and e["event"] == "start"]
    planned = rate * FIXED_SECONDS if mode == "fixed" else len(routes) * IDLE_REPEATS
    return {"planned": planned, "started": len(measured),
            "notStarted": max(0, planned - len(measured)),
            "droppedIterations": finish.get("droppedIterations", 0) if finish else None}


def alternate_coverage(mode, rate, records, routes, finish):
    if not finish or len(routes) != 18 or len(set(routes)) != 18:
        return "missing_k6_completion"
    start = [e for e in records if e["event"] == "start"]
    end = [e for e in records if e["event"] == "end"]
    keys = lambda entries: {(e["phase"], e["iteration"], e["vu"], e["route"]) for e in entries}
    if len(start) != len(keys(start)) or len(end) != len(keys(end)) or keys(start) != keys(end) or finish["httpRequests"] != len(start):
        return "unmatched_k6_request_counts"
    if Counter(e["route"] for e in end if e["phase"] == "preflight" and e["ok"]) != Counter(routes):
        return "incomplete_preflight"
    budget = request_budget(mode, rate, routes, records, finish)
    samples = [e for e in start if e["phase"] == "measure"]
    if budget["droppedIterations"]:
        return "generator_dropped_iterations"
    if budget["started"] != budget["planned"]:
        return "incomplete_schedule"
    if set(e["route"] for e in samples) != set(routes):
        return "incomplete_route_coverage"
    if mode == "idle" and (Counter(e["route"] for e in samples) != {route: IDLE_REPEATS for route in routes}
                           or set(e["activeVUs"] for e in samples) != {1}):
        return "incomplete_serial_samples"
    if mode == "fixed":
        origins = {e["scenarioStartMs"] for e in samples}
        if len(origins) != 1:
            return "inconsistent_fixed_window"
        origin = origins.pop()
        if finish["finished"] < origin + FIXED_SECONDS * 1000 or any(
                not 0 <= e["started"] - origin < FIXED_SECONDS * 1000 for e in samples):
            return "incomplete_fixed_window"
    return None


def exact_https_origin(target):
    value = urlsplit(target)
    if value.scheme != "https" or not value.hostname or value.username or value.password or value.path or value.query or value.fragment:
        raise ValueError("Supply only the approved HTTPS origin")
    return target


def summarize(records, routes, complete, seconds=MEASURE_SECONDS):
    measured = [e for e in records if e["phase"] == "measure"]
    by_route = {route: statistics([e for e in measured if e["route"] == route], complete, seconds)
                for route in routes}
    return {"complete": complete, "routes": by_route, "overall": statistics(measured, complete, seconds)}


def statistics(samples, complete, seconds=MEASURE_SECONDS):
    started = [e for e in samples if e["event"] == "start"]
    ended = [e for e in samples if e["event"] == "end"]
    good = [e for e in ended if e["ok"]]
    latency = sorted(e["elapsed"] for e in good)
    starts = sorted(e["started"] for e in started)
    errors = Counter()
    for e in ended:
        if not e["ok"]:
            kind = "body" if e["status"] == 200 else "http-" + str(e["status"])
            if e["status"] == 0:
                kind = "transport-" + str(e["errorCode"])
            errors[kind] += 1
    start_keys = {(e["vu"], e["iteration"]) for e in started}
    end_keys = {(e["vu"], e["iteration"]) for e in ended}
    missing = len(start_keys - end_keys)
    sizes = sorted(e["bodyBytes"] for e in ended if e.get("bodyBytes") is not None)
    return {
        "attempts": len(started), "successful": len(good), "errors": dict(errors),
        "failedResponses": len(ended) - len(good),
        "responseBytesMedian": percentile(sizes, .5), "responseBytesMax": max(sizes, default=None),
        "missingServerIdsOnSuccess": sum(not e.get("serverRequestId") for e in good),
        "successFraction": len(good) / len(started) if started else None,
        "missingResponses": missing, "successfulRps": len(good)/seconds if complete and seconds else None,
        "p50Ms": percentile(latency, .50), "p95Ms": percentile(latency, .95),
        "p99Ms": percentile(latency, .99), "maxMs": max(latency, default=None),
        "p95ReferenceOnly": len(good) < 100, "p99ReferenceOnly": len(good) < 1000,
        "maxStartGapMs": max((b-a for a,b in zip(starts, starts[1:])), default=None),
    }


def run_one(args):
    os.umask(0o077)
    paths = [args.token.resolve(), args.fixture.resolve(), args.manifest.resolve()]
    for path in paths:
        if not path.is_file() or path.stat().st_mode & 0o077:
            raise ValueError("Use owner-only input files (chmod 600)")
    metadata = json.loads(paths[2].read_text())
    fixtures = json.loads(paths[1].read_text())
    if args.mode != "vu" and (args.accounts != 1 or args.route_mix != "all"):
        raise ValueError("Fixed and idle baselines require a single account and all 18 routes")
    if (args.mode == "fixed") != (args.rate in FIXED_RATES):
        raise ValueError("Specify one approved rate with --mode fixed")
    if args.mode == "fixed" and (not isinstance(fixtures, dict) or fixtures.get("episodeCount") != 198):
        raise ValueError("Fixed throughput requires the 198-chapter fixture")
    if args.mode == "idle" and (not isinstance(fixtures, dict) or fixtures.get("episodeCount") not in (9, 198)):
        raise ValueError("Idle read requires the 9- or 198-chapter fixture")
    target = exact_https_origin(args.target) if args.target else None
    if target and metadata.get("approvedTarget") != target:
        raise ValueError("Match --target with approvedTarget in the private round manifest")
    if args.accounts not in (1, args.vus):
        raise ValueError("Use one control account or one independent account per target VU")
    if (args.accounts == 1 and not isinstance(fixtures, dict)) or (
            args.accounts > 1 and (not isinstance(fixtures, list) or len(fixtures) != args.accounts)):
        raise ValueError("Fixture does not match the requested account count")
    if any(metadata.get(key) is None for key in REQUIRED_MANIFEST):
        raise ValueError("Missing baseline manifest fields")
    if metadata.get("aiTokenAccountInitialized") is not True:
        raise ValueError("Confirm the fixture account has an initialized token ledger before measuring")
    if target:
        if not metadata.get("generatorType"):
            raise ValueError("Record the independent generator type in the private manifest")
        identity = {"region": metadata.get("generatorRegion") or "recorded", "instanceType": metadata["generatorType"]}
    else:
        roles = [metadata.get(k) for k in ("generatorId", "apiId", "workerId")]
        if not all(re.fullmatch(r"i-[0-9a-f]{8,17}", x or "") for x in roles) or len(set(roles)) != 3:
            raise ValueError("Provide the three distinct EC2 instance roles in the private manifest")
        identity = generator_identity()
        if (identity["region"], identity["instanceId"]) != (REGION, roles[0]):
            raise ValueError("Run on the designated independent EC2 in Seoul")
    k6 = shutil.which("k6")
    if not k6:
        raise ValueError("Install k6 on the generator")
    version = subprocess.check_output([k6, "version"], text=True).strip()
    out = new_directory(args.output, args.run_id)
    (out / "manifest.json").write_text(json.dumps({
        **metadata, "ingress": args.ingress, "routeMix": args.route_mix, "region": identity["region"], "generatorType": identity["instanceType"], "k6": version,
        "startedAtMs": int(time.time()*1000), "runId": args.run_id, "accountCount": args.accounts,
        "mode": args.mode, "targetRps": args.rate or None, "targetVUs": args.vus if args.mode == "vu" else 1 if args.mode == "idle" else None,
        "sha256": {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                   for p in [paths[1], ROOT/"aws-spring.js", ROOT/"routes.mjs", Path(__file__)]},
    }, indent=2))
    env = {"PATH":os.environ["PATH"], "HOME":str(Path.home()), "FIXTURE_FILE":str(paths[1]),
           "TOKEN_FILE":str(paths[0]), "INGRESS": args.ingress, "ROUTE_MIX":args.route_mix, "TARGET_VUS":str(args.vus), "GENERATOR_REGION":identity["region"], "RUN_ID":args.run_id,
           "BASELINE_MODE":args.mode, "REQUEST_RATE":str(args.rate or 0), "TARGET_ORIGIN":target or ""}
    command = [k6, "run", "--quiet", "--summary-mode=compact", "--log-format=raw",
               "--log-output=stdout", str(ROOT/"aws-spring.js")]
    events, routes = [], []
    finish = None
    streak = 0
    reason = None
    print("Private results:", out, flush=True)
    with (out/"events.ndjson").open("x", buffering=1) as journal, subprocess.Popen(
            command, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as process:
        try:
            for line in process.stdout:
                if not line.startswith("BASELINE "):
                    # Preserve a diagnostic category without storing the URL, token, or raw exception.
                    for marker, category in (("Invalid fixture", "invalid_fixture"),
                            ("Expected two distinct fixture jobs", "invalid_fixture_jobs"),
                            ("Check test member and token expiry", "member_or_token_expiry"),
                            ("unknown flag", "incompatible_k6_options"),
                            ("Invalid token amounts", "invalid_fixture_amounts")):
                        if marker in line:
                            reason = reason or category
                            break
                    continue  # Native HTTP warnings may contain private request URLs.
                event = json.loads(line[len("BASELINE "):])
                if event["event"] == "finish":
                    finish = event
                    journal.write(json.dumps(event) + "\n")
                    continue
                if event["event"] == "catalog":
                    routes = event["routes"]
                    continue
                journal.write(json.dumps(event, separators=(",", ":")) + "\n")
                events.append(event)
                if event["event"] == "end":
                    streak = failure_streak(streak, event)
                    if args.mode == "fixed" and not event["ok"] and reason is None:
                        reason = "first_transport_or_5xx" if streak else "first_invalid_response"
                        process.send_signal(signal.SIGINT)
                    if args.route_mix == "remaining-11" and not event["ok"] and reason is None:
                        reason = "first_failed_supplemental_request"
                        process.send_signal(signal.SIGINT)
                    if streak >= 2 and reason is None:
                        reason = "consecutive_transport_or_server_failures"
                        process.send_signal(signal.SIGINT)
                    if not event["ok"] and event["phase"] == "preflight":
                        reason = "preflight_failed_" + event["route"]
        except (KeyboardInterrupt, Exception):
            reason = reason or "interrupted"
            if process.poll() is None:
                process.send_signal(signal.SIGINT)
            raise
        finally:
            try:
                code = process.wait(timeout=12)
            except subprocess.TimeoutExpired:
                process.kill()
                code = process.wait()
            if not routes:
                reason = reason or "k6_failed_before_preflight"
            measured = [e for e in events if e["phase"] == "measure"]
            problem = (coverage_problem(events, routes, finish, args.accounts, args.vus, args.route_mix)
                       if args.mode == "vu" else alternate_coverage(args.mode, args.rate, events, routes, finish))
            seconds = FIXED_SECONDS if args.mode == "fixed" else MEASURE_SECONDS if args.mode == "vu" else None
            complete = code == 0 and reason is None and problem is None
            summary = summarize(events, routes, complete, seconds)
            evidence_ok = complete and all(r["attempts"] and not r["missingResponses"] for r in summary["routes"].values())
            valid = evidence_ok and all(not r["errors"] for r in summary["routes"].values())
            latency_routes = ("work",) if args.route_mix == "remaining-11" else ("works", "work")
            latency_pass = valid and (args.mode == "idle" or all(summary["routes"][k]["p95Ms"] < 1000 for k in latency_routes))
            summary.update({"routeMix":args.route_mix, "runId":args.run_id, "k6ExitCode":code, "stopReason":reason,
                            "measureSeconds": seconds if complete else None,
                            "firstMeasuredStartMs": min((e["started"] for e in measured), default=None),
                            "lastMeasuredEndMs": max((e["finished"] for e in measured if e["event"]=="end"), default=None),
                            "endedAtMs":int(time.time()*1000), "coverageProblem":problem,
                            "accountCount":args.accounts, "mode":args.mode, "targetRps":args.rate or None,
                            "targetVUs":args.vus if args.mode == "vu" else 1 if args.mode == "idle" else None, "k6HttpRequests":finish["httpRequests"] if finish else None,
                            "evidenceComplete":evidence_ok,
                            "checksPassed":bool(latency_pass), "preflightPasses":sum(
                                e["event"]=="end" and e["phase"]=="preflight" and e["ok"] for e in events)})
            if args.mode != "vu":
                summary["budget"] = request_budget(args.mode, args.rate, routes, events, finish)
            if args.accounts > 1:
                summary["accounts"] = {
                    str(slot): statistics([e for e in measured if e.get("accountSlot") == slot], complete)
                    for slot in range(1, args.accounts + 1)
                }
            (out/"summary.json").write_text(json.dumps(summary, indent=2))
    return 0 if summary["checksPassed"] else 1


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ["fixture","token","manifest","output"]:
        parser.add_argument("--"+key, type=Path, required=True)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--mode", choices=("vu", "fixed", "idle"), default="vu")
    parser.add_argument("--rate", type=int, choices=FIXED_RATES)
    parser.add_argument("--target")
    parser.add_argument("--ingress", choices=("production", "rolling"), default="production")
    parser.add_argument("--route-mix", choices=tuple(MIX_SIZES), default="all")
    parser.add_argument("--vus", type=int, choices=(20, 50, 100), default=20)
    parser.add_argument("--accounts", type=int, choices=(1, 20, 50, 100), default=1)
    try:
        sys.exit(run_one(parser.parse_args()))
    except (ValueError, OSError, KeyError, subprocess.SubprocessError) as error:
        sys.exit(str(error))
