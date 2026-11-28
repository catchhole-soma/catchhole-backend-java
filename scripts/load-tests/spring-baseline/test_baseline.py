import tempfile
import unittest
from pathlib import Path

import baseline


class BaselineEvidenceTest(unittest.TestCase):
    def test_cross_vu_outages_use_completion_order_across_workers(self):
        self.assertEqual(baseline.failure_streak(0, {"status": 503, "errorCode": 0}), 1)
        self.assertEqual(baseline.failure_streak(1, {"status": 0, "errorCode": 1050}), 2)
        self.assertEqual(baseline.failure_streak(1, {"status": 200, "errorCode": 0}), 0)

    def test_partial_and_rare_routes_are_visible(self):
        route = "family_tree"
        common = {"phase": "measure", "route": route, "started": 1000, "vu": 1, "iteration": 1}
        records = [
            dict(common, event="start"),
            dict(common, event="end", elapsed=12, status=200, ok=True, errorCode=0),
            dict(common, event="start", iteration=2, started=2000),
        ]
        result = baseline.summarize(records, [route, "work"], complete=False)
        self.assertFalse(result["complete"])
        graph = result["routes"][route]
        self.assertEqual((graph["attempts"], graph["successful"], graph["missingResponses"]), (2, 1, 1))
        self.assertTrue(graph["p95ReferenceOnly"])
        self.assertIsNone(graph["successfulRps"])
        self.assertEqual(result["routes"]["work"]["attempts"], 0)

    def test_run_directory_cannot_overwrite_prior_evidence(self):
        with tempfile.TemporaryDirectory() as folder:
            baseline.new_directory(Path(folder), "aws-a-01")
            with self.assertRaises(FileExistsError):
                baseline.new_directory(Path(folder), "aws-a-01")
            with self.assertRaises(ValueError):
                baseline.new_directory(Path(folder), "../escaped")


class CompleteEvidenceTest(unittest.TestCase):
    def test_twenty_accounts_need_each_preflight_and_their_own_vu_in_every_minute(self):
        routes = [f"route-{i}" for i in range(18)]
        records = []
        def pair(phase, route, slot, vu, start):
            e = dict(phase=phase, route=route, iteration=len(records), accountSlot=slot,
                     vu=vu, activeVUs=20, scenarioStartMs=0, started=start, ok=True)
            records.extend([dict(e, event="start"), dict(e, event="end", finished=start+1)])
        for slot in range(1, 21):
            for route in routes:
                pair("preflight", route, slot, 0, 0)
            for minute in range(10):
                pair("measure", routes[(slot + minute) % 18], slot, slot, 120000+60000*minute)
        def check(events):
            return baseline.coverage_problem(events, routes, dict(finished=720001, httpRequests=len(events)//2), 20)
        self.assertIsNone(check(records))
        self.assertEqual(check(records[2:]), "incomplete_preflight")
        self.assertEqual(check([{**e,"accountSlot":1} if e["phase"]=="measure" else e
                                for e in records]), "incorrect_vu_account")
        self.assertEqual(check(records[:-2]), "incomplete_account_minutes")

    def test_recognizes_only_full_20vu_window_and_all_request_receipts(self):
        routes = ["route-" + str(i) for i in range(18)]
        origin = 900000000000
        records = []
        def pair(phase, route, n, offset):
            request = {"phase":phase, "route":route, "iteration":n, "vu":1, "started":origin+offset,
                       "activeVUs":20, "scenarioStartMs":origin}
            records.extend([dict(request,event="start"),dict(request,event="end",finished=origin+offset+1,ok=True)])
        for n, route in enumerate(routes):
            pair("preflight", route, n, 0)
        for n in range(600):
            pair("measure",routes[n%18],n,120000+1000*n)
        end = {"event":"finish", "finished":origin+720011, "httpRequests":len(records)//2}
        self.assertEqual(baseline.coverage_problem(records, routes, end), None)
        self.assertIsNotNone(baseline.coverage_problem(records[2:],routes,end))
        self.assertIsNotNone(baseline.coverage_problem(records[:-2],routes,{**end,"httpRequests":len(records)//2}))
        self.assertIsNotNone(baseline.coverage_problem(records,routes,{**end,"finished":origin+160000}))
        for target in (50, 100):
            with self.subTest(target=target):
                scaled = [{**e, "activeVUs": target} for e in records]
                self.assertIsNone(baseline.coverage_problem(scaled, routes, end, target_vus=target))
                self.assertIsNotNone(baseline.coverage_problem(records, routes, end, target_vus=target))
        reduced=[{**e,"activeVUs":19} if e["phase"]=="measure" else e for e in records]
        self.assertIsNotNone(baseline.coverage_problem(reduced,routes,end))


class PortableBaselineCoverageTest(unittest.TestCase):
    def test_fixed_requested_started_and_dropped_are_distinct(self):
        routes = [f"route-{i}" for i in range(18)]
        origin = 800_000
        events = []
        def add(phase, route, i, start):
            event = dict(phase=phase, route=route, iteration=i, vu=1, started=start,
                         activeVUs=1, scenarioStartMs=origin, ok=True)
            events.extend([dict(event, event="start"), dict(event, event="end")])
        for i, route in enumerate(routes):
            add("preflight", route, i, origin)
        for i in range(1500):
            add("measure", routes[i % len(routes)], i, origin + i * 200)
        finish = {"finished":origin+300_010,"httpRequests":1518,"droppedIterations":0}
        self.assertIsNone(baseline.alternate_coverage("fixed", 5, events, routes, finish))
        stopped = events[:-2]
        self.assertEqual(baseline.request_budget("fixed", 5, routes, stopped, None),
                         dict(planned=1500, started=1499, notStarted=1, droppedIterations=None))
        continue_after_drop = {**finish, "httpRequests":1517, "droppedIterations":1}
        self.assertEqual(baseline.alternate_coverage("fixed", 5, stopped, routes, continue_after_drop),
                         "generator_dropped_iterations")

    def test_explicit_origin_does_not_accept_paths_or_credentials(self):
        self.assertEqual(baseline.exact_https_origin("https://example.test"), "https://example.test")
        for value in ("http://example.test", "https://user:pass@example.test", "https://example.test/path"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                baseline.exact_https_origin(value)
