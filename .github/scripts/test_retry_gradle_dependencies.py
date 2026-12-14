import contextlib
import importlib.util
import io
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("retry-gradle-dependencies.py")
spec = importlib.util.spec_from_file_location("retry_gradle_dependencies", SCRIPT)
retry = importlib.util.module_from_spec(spec)
spec.loader.exec_module(retry)


class RetryGradleDependenciesTest(unittest.TestCase):
    def test_rate_limit_retries_with_bounded_backoff_and_can_succeed(self):
        results = iter([(1, True), (1, True), (0, False)])
        calls, sleeps = [], []
        def run(command):
            calls.append(command)
            return next(results)
        with contextlib.redirect_stdout(io.StringIO()):
            result = retry.run_with_retry(["./gradlew", "assembleDebug"], run=run, sleep=sleeps.append)
        self.assertEqual(0, result)
        self.assertEqual(3, len(calls))
        self.assertEqual([30, 90], sleeps)

    def test_non_rate_limit_failure_is_not_retried_or_masked(self):
        calls = []
        def run(command):
            calls.append(command)
            return 7, False
        self.assertEqual(7, retry.run_with_retry(["./gradlew"], run=run, sleep=lambda _: self.fail("unexpected retry")))
        self.assertEqual(1, len(calls))

    def test_exhaustion_preserves_last_nonzero_exit(self):
        results = iter([(1, True), (5, True), (9, True)])
        sleeps = []
        with contextlib.redirect_stdout(io.StringIO()):
            code = retry.run_with_retry(["./gradlew"], run=lambda _: next(results), sleep=sleeps.append)
        self.assertEqual(9, code)
        self.assertEqual([30, 90], sleeps)

    def test_real_subprocess_streams_output_and_detects_429(self):
        with tempfile.TemporaryDirectory() as directory:
            executable = Path(directory) / "fake-gradle"
            executable.write_text('#!/bin/sh\necho "Received status code 429 from server"\nexit 11\n')
            executable.chmod(0o755)
            with contextlib.redirect_stdout(io.StringIO()) as output:
                result = retry.execute([str(executable)])
        self.assertEqual((11, True), result)
        self.assertIn("Received status code 429", output.getvalue())

    def test_failure_summary_is_repeated_after_stacktrace(self):
        with tempfile.TemporaryDirectory() as directory:
            executable = Path(directory) / "fake-gradle"
            executable.write_text('#!/bin/sh\nprintf "* What went wrong:\nExecution failed for task prefetch.\n> Exact cause\n\n* Try:\nstacktrace tail\n"\nexit 1\n')
            executable.chmod(0o755)
            with contextlib.redirect_stdout(io.StringIO()) as output:
                result = retry.execute([str(executable)])
        self.assertEqual((1, False), result)
        self.assertIn("Pre-device Gradle failure summary:\nExecution failed for task prefetch.\n> Exact cause", output.getvalue())

    def test_missing_command_and_connected_test_are_rejected(self):
        for command in ([], ["./gradlew", ":app:connectedDebugAndroidTest"],
                        [*retry.PRE_DEVICE_COMMAND, ":app:connectedCheck"]):
            result = subprocess.run([sys.executable, str(SCRIPT), *command], capture_output=True, text=True)
            self.assertEqual(2, result.returncode, result.stderr)

    def test_ci_only_wraps_pre_device_build_and_prefetch(self):
        workflow = SCRIPT.parents[1] / "workflows" / "android-ci.yml"
        text = workflow.read_text(encoding="utf-8")
        self.assertEqual(3, text.count("python3 .github/scripts/retry-gradle-dependencies.py ./gradlew"))
        self.assertEqual(3, text.count(":app:ciPrefetchAndroidTestDependencies"))
        self.assertEqual(2, text.count("name: Download same-run Gradle module dependencies"))
        self.assertEqual(2, text.count("name: Restore same-run Gradle module dependencies"))
        script = SCRIPT.with_name("run-device-tests.sh").read_text(encoding="utf-8")
        self.assertNotIn("retry-gradle-dependencies.py", script)
        self.assertIn(":app:connectedDebugAndroidTest", script)


if __name__ == "__main__":
    unittest.main()
