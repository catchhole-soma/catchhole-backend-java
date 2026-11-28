"""Sample the public Spring API from the existing Seoul EC2 generator during the first cutover."""
import argparse
import concurrent.futures
import json
import os
import threading
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from baseline import generator_identity, new_directory, percentile


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inputs", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--write-work-title", required=True)
    parser.add_argument("--seconds", type=int, required=True)
    parser.add_argument("--ingress", choices=["production", "rolling"], required=True)
    args = parser.parse_args()
    if not 10 <= args.seconds <= 1200:
        parser.error("Use a 10–1200 second observation window")
    os.umask(0o077)
    if generator_identity()["region"] != "ap-northeast-2":
        parser.error("Expected the Seoul EC2 generator")
    for name in ("fixture.json", "access"):
        if (args.inputs / name).stat().st_mode & 0o077:
            parser.error("Inputs must be owner-only")
    fixture = json.loads((args.inputs / "fixture.json").read_text())
    token = (args.inputs / "access").read_text().strip()
    origin = "https://api.catchhole.com" if args.ingress == "production" else "https://api-rolling.catchhole.com"
    local = threading.local()

    def request(path, payload=None):
        if not hasattr(local, "client"):
            local.client = build_opener(ProxyHandler({}), NoRedirect())
        headers = {"Authorization": "Bearer " + token, "Accept": "application/json"}
        data = None
        if payload is not None:
            headers["Content-Type"] = "application/json"
            data = json.dumps(payload).encode()
        req = Request(origin + "/api/v1" + path, headers=headers, data=data, method="GET" if data is None else "PATCH")
        try:
            with local.client.open(req, timeout=5) as response:
                body = json.load(response)
                return response.status, body.get("data") if body.get("success") is True else None
        except HTTPError as err:
            return err.code, None
        except (OSError, ValueError):
            return 0, None

    status, member = request("/auth/me")
    assert status == 200 and member["id"] == fixture["memberId"]
    selected = fixture["workId"]
    status, works = request("/works")
    assert status == 200 and len(works) == fixture["workCount"]
    owned = [w for w in works if w.get("title") == args.write_work_title and w.get("id") != selected]
    assert len(owned) == 1, "Expected one dedicated write work distinct from the measured work"
    write_path = "/works/" + owned[0]["id"]
    status, original = request(write_path)
    assert status == 200 and original["title"] == args.write_work_title and original["description"] in (None, "")
    original_values = {k: original[k] for k in ("title", "genre", "description")}
    status, primary = request("/works/" + selected)
    assert status == 200 and primary["id"] == selected and primary["latestEpisodeNo"] == fixture["episodeCount"]
    directory = new_directory(args.output, args.run_id)
    journal = (directory / "events.ndjson").open("x", buffering=1)
    lock = threading.Lock()
    errors = threading.Event()
    records = []
    origin_ns = time.monotonic_ns()
    wall_ms = time.time_ns() // 1_000_000

    def clock_ms():
        return (time.monotonic_ns() - origin_ns) // 1_000_000

    def sample(route, planned, path, verify, payload=None):
        start = clock_ms()
        status, value = request(path, payload)
        try:
            valid = status == 200 and bool(verify(value))
        except (TypeError, KeyError, AttributeError):
            valid = False
        row = dict(route=route, plannedMs=planned, startedMs=start, finishedMs=clock_ms(), status=status, valid=valid)
        with lock:
            records.append(row)
            journal.write(json.dumps(row) + "\n")
        if not valid:
            errors.set()
        return valid, value

    marker = [original_values["description"]]
    def write_pair(slot):
        value = f"GH446 {args.run_id} {slot // 5000}"
        assert len(value) <= 50
        marker[0] = value
        saved, _ = sample("patch", slot, write_path, lambda w: w["description"] == value,
                          {**original_values, "description": value})
        # Even an ambiguous PATCH is reconciled by GET, and is never resent.
        read, _ = sample("read_back", slot, write_path, lambda w: w["description"] == value)
        return saved and read

    restored = False
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
            jobs = []
            writer = None
            for slot in range(0, args.seconds * 1000, 500):
                time.sleep(max(0, (slot - clock_ms()) / 1000))
                if errors.is_set() or (directory / "stop").exists():
                    break
                jobs.append(pool.submit(sample, "works", slot, "/works",
                                        lambda rows: len(rows) == fixture["workCount"] and any(w["id"] == selected for w in rows)))
                jobs.append(pool.submit(sample, "work", slot, "/works/" + selected, lambda w: w["id"] == selected))
                if slot % 5000 == 0:
                    if writer and not writer.done():
                        errors.set()
                        break
                    writer = pool.submit(write_pair, slot)
                    jobs.append(writer)
            for job in jobs:
                job.result()
    finally:
        status, live = request(write_path)
        if status == 200 and all(live.get(k) == original_values[k] for k in ("title", "genre")):
            if live["description"] == marker[0] and marker[0] != original_values["description"]:
                request(write_path, original_values)
            status, live = request(write_path)
            restored = status == 200 and all(live.get(k) == v for k, v in original_values.items())
        journal.close()
        aggregate = {}
        for route in ("works", "work", "patch", "read_back"):
            rows = sorted((r for r in records if r["route"] == route), key=lambda r: r["startedMs"])
            durations = sorted(r["finishedMs"] - r["startedMs"] for r in rows)
            gaps = [r["startedMs"] - prev["startedMs"] for prev, r in zip(rows, rows[1:])]
            aggregate[route] = dict(attempted=len(rows), valid=sum(r["valid"] for r in rows),
                                    maxStartGapMs=max(gaps, default=None), p95Ms=percentile(durations, .95),
                                    maxStartLatenessMs=max((r["startedMs"] - r["plannedMs"] for r in rows), default=None))
        complete = all(aggregate[r]["attempted"] == args.seconds * 2 for r in ("works", "work"))
        summary = dict(completedFullWindow=complete, runId=args.run_id, ingress=args.ingress, startEpochMs=wall_ms, observedMs=clock_ms(),
                       plannedSeconds=args.seconds, restored=restored, failed=errors.is_set(), routes=aggregate)
        (directory / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
        print(json.dumps(summary), flush=True)
    return int(errors.is_set() or not restored or not complete)


if __name__ == "__main__":
    raise SystemExit(main())
