import subprocess
import unittest
from unittest.mock import patch

from should_run_16kb_smoke import changed_paths, coverage_mode, needs_16kb_smoke


class ShouldRun16KbSmokeTest(unittest.TestCase):
    def test_release_tag_and_manual_run_always_require_smoke(self):
        self.assertTrue(needs_16kb_smoke(event_name="push", ref="refs/tags/v1.2.3"))
        self.assertTrue(needs_16kb_smoke(event_name="workflow_dispatch", ref="refs/heads/master"))

    def test_native_and_toolchain_changes_require_smoke(self):
        for path in (
            "app/src/main/cpp/stockfish_jni.cpp",
            "app/src/main/java/com/example/chessmentor/data/engine/StockfishEngine.kt",
            "app/src/androidTest/java/com/example/chessmentor/data/engine/StockfishSearchTest.kt",
            "app/src/main/jniLibs/arm64-v8a/libstockfish-lib.so",
            "gradle.properties",
            "app/build.gradle.kts",
            "app/src/main/AndroidManifest.xml",
            ".github/scripts/fetch-nnue.sh",
            ".github/scripts/run-device-tests.sh",
            ".github/scripts/device_test_diagnostics.py",
            ".github/scripts/capture_device_events.py",
            ".github/scripts/capture_device_resources.py",
            ".github/scripts/verify_focused_device_results.py",
            ".github/scripts/gradle_build_cache_bundle.py",
            ".github/scripts/verify_native_elf.py",
            "gradle/libs.versions.toml",
            "gradle/wrapper/gradle-wrapper.properties",
            ".github/workflows/android-ci.yml",
        ):
            with self.subTest(path=path):
                self.assertTrue(needs_16kb_smoke(event_name="pull_request", ref="refs/pull/1/merge", paths=[path]))

    def test_unrelated_docs_and_ui_changes_do_not_require_extra_emulator(self):
        paths = ["README.md", "app/src/main/java/com/example/chessmentor/presentation/ui/HomeScreen.kt"]
        self.assertFalse(needs_16kb_smoke(event_name="pull_request", ref="refs/pull/1/merge", paths=paths))

    def test_initial_push_fails_closed_to_running_smoke(self):
        self.assertTrue(
            needs_16kb_smoke(
                event_name="push",
                ref="refs/heads/arena/example",
                before_sha="0" * 40,
            )
        )

    def test_unknown_event_does_not_trigger_the_job(self):
        self.assertFalse(needs_16kb_smoke(event_name="schedule", ref="refs/heads/master"))

    def test_coverage_modes_preserve_full_release_and_manual(self):
        for event, ref, expected in (
            ("push", "refs/heads/master", "smoke"),
            ("pull_request", "refs/pull/1/merge", "smoke"),
            ("push", "refs/tags/v1.2.3", "full"),
            ("workflow_dispatch", "refs/heads/master", "full"),
        ):
            with self.subTest(event=event, ref=ref):
                self.assertEqual(expected, coverage_mode(event_name=event, ref=ref, required=True))
        self.assertEqual("none", coverage_mode(event_name="push", ref="refs/heads/master", required=False))
        with self.assertRaises(ValueError):
            coverage_mode(event_name="schedule", ref="refs/heads/master", required=True)

    def test_workflow_connects_mode_to_verified_focused_engine_and_full_default(self):
        from pathlib import Path
        text = (Path(__file__).resolve().parents[1] / "workflows/android-ci.yml").read_text()
        job = text.split("  page-size-16kb-smoke:", 1)[1]
        self.assertIn("mode: ${{ steps.scope.outputs.mode }}", text)
        self.assertIn("FOCUSED_PROBE_GROUP: ${{ needs.page-size-16kb-scope.outputs.mode == 'smoke' && 'engine' || '' }}", job)
        self.assertIn('case "$COVERAGE_MODE" in', job)
        self.assertIn('REQUIRE_16KB_PAGE_SIZE=true REQUIRE_VERIFIED_NNUE=true bash .github/scripts/run-device-tests.sh', job)

    @patch("should_run_16kb_smoke.subprocess.run")
    def test_pull_request_diff_uses_base_to_head_merge_range(self, run):
        run.return_value = subprocess.CompletedProcess(
            args=[], returncode=0, stdout="app/src/main/cpp/bridge.cpp\nREADME.md\n", stderr=""
        )
        paths = changed_paths("base-sha", "head-sha", pull_request=True)
        self.assertEqual(paths, ["app/src/main/cpp/bridge.cpp", "README.md"])
        run.assert_called_once_with(
            ["git", "diff", "--name-only", "base-sha...head-sha"],
            check=True,
            capture_output=True,
            text=True,
        )


if __name__ == "__main__":
    unittest.main()
