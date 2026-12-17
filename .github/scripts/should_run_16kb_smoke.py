#!/usr/bin/env python3
"""Decide whether a change needs the Android 16 KB runtime smoke test."""
from __future__ import annotations

import argparse
import fnmatch
import os
import subprocess
import sys
from pathlib import Path

RELEVANT_PATHS = (
    "app/src/main/cpp/**",
    "app/src/main/java/com/example/chessmentor/data/engine/**",
    "app/src/androidTest/java/com/example/chessmentor/data/engine/**",
    "app/src/main/jniLibs/**",
    "app/src/main/AndroidManifest.xml",
    "app/build.gradle.kts",
    "gradle/libs.versions.toml",
    "gradle/wrapper/**",
    "build.gradle.kts",
    "settings.gradle.kts",
    "gradle.properties",
    ".github/workflows/android-ci.yml",
    ".github/scripts/should_run_16kb_smoke.py",
    ".github/scripts/run-device-tests.sh",
    ".github/scripts/device_test_diagnostics.py",
    ".github/scripts/capture_device_events.py",
    ".github/scripts/capture_device_resources.py",
    ".github/scripts/verify_focused_device_results.py",
    ".github/scripts/gradle_build_cache_bundle.py",
    ".github/scripts/fetch-nnue.sh",
    ".github/scripts/verify_native_elf.py",
)
ZERO_SHA = "0" * 40


def changed_paths(base_sha: str, head_sha: str, *, pull_request: bool) -> list[str]:
    revision = f"{base_sha}...{head_sha}" if pull_request else f"{base_sha} {head_sha}"
    result = subprocess.run(
        ["git", "diff", "--name-only", *revision.split()],
        check=True,
        capture_output=True,
        text=True,
    )
    return [line for line in result.stdout.splitlines() if line]


def needs_16kb_smoke(
    *,
    event_name: str,
    ref: str,
    base_sha: str = "",
    head_sha: str = "",
    before_sha: str = "",
    paths: list[str] | None = None,
) -> bool:
    if ref.startswith("refs/tags/v") or event_name == "workflow_dispatch":
        return True
    if event_name not in {"pull_request", "push"}:
        return False
    if event_name == "push" and (not before_sha or before_sha == ZERO_SHA):
        return True

    for path in paths or []:
        if any(fnmatch.fnmatchcase(path, pattern) for pattern in RELEVANT_PATHS):
            return True
    return False


def coverage_mode(*, event_name: str, ref: str, required: bool) -> str:
    """Select full release/manual coverage, a focused change check, or no job."""
    if not required:
        return "none"
    if ref.startswith("refs/tags/v") or event_name == "workflow_dispatch":
        return "full"
    if event_name in {"push", "pull_request"}:
        return "smoke"
    raise ValueError(f"Unsupported event for required 16 KB coverage: {event_name}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--event-name", default=os.environ.get("GITHUB_EVENT_NAME", ""))
    parser.add_argument("--ref", default=os.environ.get("GITHUB_REF", ""))
    parser.add_argument("--base-sha", default=os.environ.get("BASE_SHA", ""))
    parser.add_argument("--head-sha", default=os.environ.get("HEAD_SHA", ""))
    parser.add_argument("--before-sha", default=os.environ.get("BEFORE_SHA", ""))
    parser.add_argument("--output", type=Path, default=Path(os.environ.get("GITHUB_OUTPUT", "/dev/stdout")))
    args = parser.parse_args()

    try:
        paths: list[str] = []
        if args.event_name == "pull_request":
            if not args.base_sha or not args.head_sha:
                raise ValueError("pull_request event requires base and head SHAs")
            paths = changed_paths(args.base_sha, args.head_sha, pull_request=True)
        elif args.event_name == "push" and args.ref.startswith("refs/heads/"):
            if args.before_sha and args.before_sha != ZERO_SHA:
                paths = changed_paths(args.before_sha, args.head_sha, pull_request=False)
        run = needs_16kb_smoke(
            event_name=args.event_name,
            ref=args.ref,
            before_sha=args.before_sha,
            paths=paths,
        )
        mode = coverage_mode(event_name=args.event_name, ref=args.ref, required=run)
        with args.output.open("a", encoding="utf-8") as output:
            output.write(f"run={'true' if run else 'false'}\nmode={mode}\n")
        print(f"16 KB runtime coverage: {mode}; inspected {len(paths)} changed path(s)")
    except (OSError, subprocess.CalledProcessError, ValueError) as exc:
        print(f"16 KB smoke scope detection failed closed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
