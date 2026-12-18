#!/usr/bin/env python3
"""Retry a pre-device Gradle build only for an explicit HTTP 429 response.

The wrapped command must not run tests. Device/instrumentation failures are never
retried here, and each attempt's output remains visible in the calling CI log.
"""
from __future__ import annotations

import subprocess
import sys
import time
from collections.abc import Callable, Sequence

RATE_LIMIT_MESSAGE = "Received status code 429 from server"
BACKOFF_SECONDS = (30, 90)
PRE_DEVICE_COMMAND = (
    "./gradlew", ":app:assembleDebug", ":app:assembleDebugAndroidTest",
    ":app:ciPrefetchAndroidTestDependencies",
)


def execute(command: Sequence[str]) -> tuple[int, bool]:
    try:
        process = subprocess.Popen(
            command,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
        )
    except OSError as error:
        print(f"Cannot start pre-device build: {error}", file=sys.stderr, flush=True)
        return 127, False
    rate_limited = False
    failure_summary: list[str] = []
    collecting_failure = False
    assert process.stdout is not None
    with process.stdout:
        for line in process.stdout:
            print(line, end="", flush=True)
            if RATE_LIMIT_MESSAGE in line:
                rate_limited = True
            if line.strip() == "* What went wrong:":
                failure_summary = []
                collecting_failure = True
            elif collecting_failure and line.startswith(("* Try:", "* Exception is:")):
                collecting_failure = False
            elif collecting_failure and line.strip() and len(failure_summary) < 12:
                failure_summary.append(line.strip()[:500])
    code = process.wait()
    if code != 0 and failure_summary:
        print("Pre-device Gradle failure summary:", flush=True)
        for line in failure_summary:
            print(line, flush=True)
    return (128 - code if code < 0 else code), rate_limited


def run_with_retry(
    command: Sequence[str],
    *,
    run: Callable[[Sequence[str]], tuple[int, bool]] = execute,
    sleep: Callable[[float], None] = time.sleep,
) -> int:
    for attempt in range(len(BACKOFF_SECONDS) + 1):
        code, rate_limited = run(command)
        if code == 0:
            return 0
        if not rate_limited or attempt == len(BACKOFF_SECONDS):
            return code
        delay = BACKOFF_SECONDS[attempt]
        print(f"Pre-device build received HTTP 429; retrying in {delay}s "
              f"(attempt {attempt + 2}/{len(BACKOFF_SECONDS) + 1}).", flush=True)
        sleep(delay)
    raise AssertionError("unreachable")


def main() -> int:
    command = sys.argv[1:]
    if not command:
        print("Usage: retry-gradle-dependencies.py COMMAND [ARGS...]", file=sys.stderr)
        return 2
    # Restrict this helper to the exact pre-device tasks; never retry test tasks.
    if tuple(command[:len(PRE_DEVICE_COMMAND)]) != PRE_DEVICE_COMMAND:
        print("Refusing a command other than the pre-device build", file=sys.stderr)
        return 2
    args = command[len(PRE_DEVICE_COMMAND):]
    i = 0
    while i < len(args):
        if args[i] == "--init-script":
            i += 1
            if i == len(args) or args[i] != ".github/scripts/prefetch-android-test-deps.gradle":
                print("Invalid prefetch init script", file=sys.stderr)
                return 2
        elif not args[i].startswith("-"):
            print("Refusing additional Gradle tasks or arguments", file=sys.stderr)
            return 2
        i += 1
    return run_with_retry(command)


if __name__ == "__main__":
    sys.exit(main())
