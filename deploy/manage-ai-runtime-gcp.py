#!/usr/bin/env python3
"""Run the preserved AI scheduler with GCP Compose overlays, without rendering secrets."""

import argparse
import hashlib
import importlib.util
import json
import sys
from pathlib import Path


SOURCE_RELEASE = "2224096347a5a4981fa369313afaa3c516ae95ee"
SOURCE_SHA256 = "5e9abb9422fe1e155cd57e02757f23fb5169ccd63b659f8d217103b0a5c2dda6"
DEFAULT_RELEASE = Path("/opt/catchhole/releases") / SOURCE_RELEASE


def load_runtime(release):
    """Load the unchanged source helper only after verifying its preserved identity."""
    release = Path(release).resolve()
    if release.name != SOURCE_RELEASE:
        raise ValueError("SOURCE_RELEASE_MISMATCH")
    helper = release / "manage-ai-runtime.py"
    if hashlib.sha256(helper.read_bytes()).hexdigest() != SOURCE_SHA256:
        raise ValueError("SOURCE_RUNTIME_DIGEST_MISMATCH")
    spec = importlib.util.spec_from_file_location("catchhole_preserved_ai_runtime", helper)
    source = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(source)

    class GcpRuntime(source.Runtime):
        def __init__(self, directory, release, image=None):
            super().__init__(directory, release, image)
            self.environment.setdefault("DOCKER_CONFIG", str(self.directory / "registry"))

        def compose(self, kind, *args, timeout=180, allowed_codes=(0,)):
            if kind not in {"worker", "retrieval"}:
                return super().compose(kind, *args, timeout=timeout, allowed_codes=allowed_codes)
            files = [self.directory / "worker.env"]
            if kind != "worker":
                files.append(self.directory / (kind + ".env"))
            files.append(self.directory / "s3-worker.env")
            overlay = self.directory / ("compose." + kind + ".gcp.yml")
            for file in [*files, overlay]:
                if not file.is_file():
                    raise source.DeploymentError("MISSING_" + file.name.upper().replace(".", "_").replace("-", "_"))
            command_args = ["docker", "compose"]
            for file in files:
                command_args += ["--env-file", str(file)]
            command_args += [
                "-f", str(self.release / ("compose." + kind + ".prod.yml")),
                "-f", str(overlay), *args,
            ]
            return source.command(
                command_args, env=self.environment, timeout=timeout, allowed_codes=allowed_codes
            )

    source.Runtime = GcpRuntime
    return source


def main():
    # The preserved parser still owns every public mode, lock, exit code and result.
    parser = argparse.ArgumentParser(add_help=False)
    parser.add_argument("--release", default=str(DEFAULT_RELEASE))
    args, _ = parser.parse_known_args()
    try:
        source = load_runtime(args.release)
        return source.main()
    except Exception:
        # File/import errors must not expose configuration values or tracebacks.
        print(json.dumps({"state": "FAILED", "code": "GCP_RUNTIME_CONFIGURATION_FAILURE"}))
        return 2


if __name__ == "__main__":
    sys.exit(main())
