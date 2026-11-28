#!/usr/bin/env python3
"""Roll the preconfigured S1/S2 API group one node at a time from the serialized deployment job."""
import json
import os
import re
import shlex
import subprocess
import sys
import time
from pathlib import Path

REPO = "ghcr.io/catchhole-soma/catchhole-backend-java"
DIGEST = re.compile(re.escape(REPO) + r"@sha256:[0-9a-f]{64}")
INSTANCE = re.compile(r"i-[0-9a-f]{17}")
ROOT = Path(__file__).resolve().parent
PORT = 8082

class UncertainCommand(Exception):
    """The node command may still run. Leave its target isolated."""

class CommandFailed(Exception):
    """SSM reported a terminal node-side failure."""

def aws(*args):
    result = subprocess.run(["aws", "--no-cli-pager", "--output", "json", *args],
                            check=True, capture_output=True, text=True)
    return json.loads(result.stdout) if result.stdout.strip() else {}

class Deployment:
    def __init__(self, group, nodes, path):
        if not all(INSTANCE.fullmatch(n) for n in nodes) or len(set(nodes)) != 2:
            raise ValueError("Expected two distinct API instance IDs")
        if not re.fullmatch(r"arn:aws:elasticloadbalancing:ap-northeast-2:[0-9]{12}:targetgroup/[A-Za-z0-9-]+/[0-9a-f]{16}", group):
            raise ValueError("Expected a Seoul target group")
        self.group, self.nodes, self.path = group, nodes, path

    def state(self, node):
        reply = aws("elbv2", "describe-target-health", "--target-group-arn", self.group,
                    "--targets", f"Id={node},Port={PORT}")
        return reply["TargetHealthDescriptions"][0]["TargetHealth"]["State"]

    def require_peer(self, peer):
        if self.state(peer) != "healthy":
            raise RuntimeError("Serving peer is not healthy")

    def traffic(self, action, node):
        aws("elbv2", action + "-targets", "--target-group-arn", self.group,
            "--targets", f"Id={node},Port={PORT}")

    def wait_state(self, node, state, seconds):
        until = time.monotonic() + seconds
        while time.monotonic() < until:
            if self.state(node) == state:
                return
            time.sleep(5)
        raise TimeoutError("Target did not reach " + state)

    def node(self, instance, action, image=""):
        body = (ROOT / "rolling-api-node.sh").read_text()
        command = ("DEPLOY_PATH=" + shlex.quote(self.path) + " bash -s -- " +
                   shlex.join([action, image]) + " <<'ROLLING_NODE_SCRIPT'\n" + body + "\nROLLING_NODE_SCRIPT")
        args = json.dumps({"commands": [command], "executionTimeout": ["600"]})
        cid = aws("ssm", "send-command", "--instance-ids", instance, "--document-name", "AWS-RunShellScript",
                  "--parameters", args)["Command"]["CommandId"]
        print(f"{action}: SSM {cid}", flush=True)
        deadline = time.monotonic() + 650
        while time.monotonic() < deadline:
            try:
                inv = aws("ssm", "get-command-invocation", "--command-id", cid, "--instance-id", instance)
            except subprocess.CalledProcessError as err:
                if "InvocationDoesNotExist" not in err.stderr:
                    raise UncertainCommand("Command state unavailable") from err
            else:
                status = inv["Status"]
                if status == "Success":
                    value = inv["StandardOutputContent"].strip()
                    if not DIGEST.fullmatch(value):
                        raise CommandFailed("Unexpected node image result")
                    return value
                if status in ("TimedOut", "Cancelled"):
                    raise UncertainCommand("Confirm node execution has stopped before recovery")
                if status == "Failed":
                    raise CommandFailed(f"Node operation ended with {status}")
            time.sleep(3)
        raise UncertainCommand("Node command has no confirmed terminal state")

    def run(self, tag):
        res = aws("elbv2", "describe-target-health", "--target-group-arn", self.group)
        registered = [(x["Target"]["Id"], x["Target"]["Port"]) for x in res["TargetHealthDescriptions"]]
        if any(n not in self.nodes or p != PORT for n, p in registered):
            raise ValueError("Unexpected target in rolling group")
        nodes = sorted(self.nodes, key=lambda n: self.state(n) == "healthy")
        self.require_peer(nodes[1])
        wanted = [self.node(n, "prepare", tag) for n in nodes]
        if wanted[0] != wanted[1]:
            raise ValueError("Candidate image digests differ")
        for index, node in enumerate(nodes):
            self.replace(node, nodes[1 - index], wanted[0])
        for node in nodes:
            self.require_peer(node)
            if self.node(node, "inspect") != wanted[0]:
                raise RuntimeError("Final node digest differs")

    def replace(self, node, peer, wanted):
        self.require_peer(peer)
        healthy = self.state(node) == "healthy"
        if healthy:
            previous = self.node(node, "inspect")
            if previous == wanted:
                return
            if self.node(node, "checkpoint") != previous:
                raise RuntimeError("Node digest changed while checkpointing")
        else:
            # The previous run persisted the last serving digest before it drained this node.
            previous = self.node(node, "previous")
        self.require_peer(peer)
        self.traffic("deregister", node)
        self.wait_state(node, "unused", 420)
        self.require_peer(peer)
        try:
            if self.node(node, "switch", wanted) != wanted:
                raise CommandFailed("Candidate digest mismatch")
            self.traffic("register", node)
            self.wait_state(node, "healthy", 180)
            if self.node(node, "inspect") != wanted:
                raise CommandFailed("Registered node failed its work probe")
        except (CommandFailed, TimeoutError):
            self.require_peer(peer)
            self.traffic("deregister", node)
            self.wait_state(node, "unused", 420)
            if self.node(node, "switch", previous) != previous:
                raise RuntimeError("Rollback digest mismatch")
            self.traffic("register", node)
            self.wait_state(node, "healthy", 180)
            raise

if __name__ == "__main__":
    sha = os.environ["DEPLOY_SHA"]
    if not re.fullmatch(r"[a-f0-9]{40}", sha):
        sys.exit("Invalid deployment SHA")
    deploy = Deployment(os.environ["API_ROLLING_TARGET_GROUP_ARN"],
                        [os.environ["API_EC2_INSTANCE_ID"], os.environ["API_EC2_SECOND_INSTANCE_ID"]],
                        os.environ.get("API_EC2_DEPLOY_PATH") or "/opt/catchhole")
    deploy.run(REPO + ":sha-" + sha[:7])
