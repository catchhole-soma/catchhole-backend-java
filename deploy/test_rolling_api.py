"""Exercise the traffic-ordering contract without contacting AWS."""
import importlib.util
import unittest
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("rolling_api", Path(__file__).with_name("rolling-api.py"))
roll = importlib.util.module_from_spec(spec)
spec.loader.exec_module(roll)
S1, S2 = "i-" + "1" * 17, "i-" + "2" * 17
GROUP = "arn:aws:elasticloadbalancing:ap-northeast-2:111111111111:targetgroup/api/" + "1" * 16
OLD, NEW = [roll.REPO + "@sha256:" + x * 64 for x in "ab"]


class Fake(roll.Deployment):
    def __init__(self):
        super().__init__(GROUP, [S1, S2], "/opt/catchhole")
        self.states = {S1: "healthy", S2: "healthy"}
        self.images = {S1: OLD, S2: OLD}
        self.saved = {}
        self.switches = []
        self.fail_switch = None
        self.uncertain = None

    def state(self, node):
        return self.states[node]

    def node(self, instance, action, image=""):
        if action == "prepare":
            return NEW
        if action == "previous":
            return self.saved[instance]
        if action == "checkpoint":
            self.saved[instance] = self.images[instance]
        if action == "switch":
            self.switches.append((instance, image))
            if (instance, image) == self.uncertain:
                raise roll.UncertainCommand("SSM unavailable")
            if (instance, image) == self.fail_switch:
                raise roll.CommandFailed("Readiness failed")
            self.images[instance] = image
        return self.images[instance]

    def traffic(self, action, node):
        if action == "deregister":
            assert self.state(S1 if node == S2 else S2) == "healthy"
            self.states[node] = "unused"
        else:
            self.states[node] = "healthy"

    def wait_state(self, node, state, seconds):
        assert self.state(node) == state

    def release(self):
        described = [{"Target": {"Id": n, "Port": roll.PORT}} for n in self.nodes]
        with patch.object(roll, "aws", return_value={"TargetHealthDescriptions": described}):
            self.run(roll.REPO + ":sha-1234567")


class RolloutTest(unittest.TestCase):
    def test_serialized_success_and_retry(self):
        d = Fake()
        d.release()
        d.release()
        self.assertEqual(d.switches, [(S1, NEW), (S2, NEW)])

    def test_first_failure_restores_without_touching_second(self):
        d = Fake()
        d.fail_switch = (S1, NEW)
        with self.assertRaises(roll.CommandFailed):
            d.release()
        self.assertEqual(d.switches, [(S1, NEW), (S1, OLD)])
        self.assertEqual(d.states, {S1: "healthy", S2: "healthy"})

    def test_second_failure_leaves_successful_first_healthy(self):
        d = Fake()
        d.fail_switch = (S2, NEW)
        with self.assertRaises(roll.CommandFailed):
            d.release()
        self.assertEqual(d.switches, [(S1, NEW), (S2, NEW), (S2, OLD)])
        self.assertEqual(d.images, {S1: NEW, S2: OLD})

    def test_unknown_ssm_outcome_never_races_a_rollback(self):
        d = Fake()
        d.uncertain = (S1, NEW)
        with self.assertRaises(roll.UncertainCommand):
            d.release()
        self.assertEqual(d.switches, [(S1, NEW)])
        self.assertEqual(d.states, {S1: "unused", S2: "healthy"})
        d.uncertain = None
        d.release()
        self.assertEqual(d.images, {S1: NEW, S2: NEW})

    def test_never_drains_the_last_healthy_target(self):
        d = Fake()
        d.states[S2] = "unhealthy"
        with self.assertRaises(RuntimeError):
            d.replace(S1, S2, NEW)
        self.assertEqual(d.switches, [])
        self.assertEqual(d.states[S1], "healthy")


if __name__ == "__main__":
    unittest.main()
