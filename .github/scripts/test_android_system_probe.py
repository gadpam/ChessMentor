import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


class AndroidSystemProbeTest(unittest.TestCase):
    def run_probe(self, **overrides):
        scripts = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / '.github/scripts'
            target.mkdir(parents=True)
            for name in ('run-android-system-probe.sh', 'capture_device_events.py', 'device_test_diagnostics.py'):
                shutil.copy(scripts / name, target / name)
            bindir = root / 'bin'
            bindir.mkdir()
            adb = bindir / 'adb'
            adb.write_text('''#!/usr/bin/env bash
printf '%s\\n' "$*" >> "$RUNNER_TEMP/commands.txt"
case "$*" in
  "shell getconf PAGE_SIZE") echo "${FAKE_PAGE:-16384}" ;;
  "shell pm list packages")
    echo 'package:android'
    if [[ "${FAKE_APP_INSTALLED:-no}" == yes ]]; then echo 'package:com.example.chessmentor'; fi ;;
  "shell pidof system_server")
    count=$(cat "$RUNNER_TEMP/pid-count" 2>/dev/null || echo 0)
    count=$((count+1)); echo "$count" > "$RUNNER_TEMP/pid-count"
    if [[ "${FAKE_RESTART:-no}" == yes && $count -gt 1 ]]; then echo 333; else echo 222; fi ;;
  "shell device_config get activity_manager max_cached_processes")
    if [[ "${FAKE_COMMAND_FAILURE:-no}" == yes ]]; then exit 3; fi
    echo 1024 ;;
  "shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    if [[ "${FAKE_QUERY_FAILURE:-no}" == yes ]]; then exit 4; fi
    echo 'com.android.launcher/.Launcher' ;;
  "shell cmd package query-services --brief -a android.speech.RecognitionService")
    if [[ "${FAKE_SERVICE_QUERY_FAILURE:-no}" == yes ]]; then exit 5; fi
    if [[ "${FAKE_NO_SERVICES:-no}" == yes ]]; then echo 'No services found'; else echo 'com.android.test/.RecognitionService'; fi ;;
  "shell getprop ro.build.fingerprint") echo 'test/fingerprint' ;;
  "logcat -b all -v threadtime") echo 'Fatal signal 11 in system_server' ;;
  *) echo ok ;;
esac
''', encoding='utf-8')
            adb.chmod(0o755)
            android_home = root / 'sdk'
            (android_home / 'emulator').mkdir(parents=True)
            emulator = android_home / 'emulator/emulator'
            emulator.write_text('#!/bin/sh\necho emulator-test\n', encoding='utf-8')
            emulator.chmod(0o755)
            env = dict(os.environ, PATH=f'{bindir}:{os.environ["PATH"]}', RUNNER_TEMP=str(root),
                       ANDROID_HOME=str(android_home), PROBE_TARGET='google_apis_ps16k',
                       PROBE_EXPECTED_PAGE_SIZE='16384', PROBE_ITERATIONS='2', PROBE_DELAY_SECONDS='0')
            env.update(overrides)
            run = subprocess.run(['bash', str(target / 'run-android-system-probe.sh')], cwd=root,
                                 env=env, capture_output=True, text=True, timeout=20, check=False)
            commands = (root / 'commands.txt').read_text() if (root / 'commands.txt').exists() else ''
            environment = root / 'android-system-probe/environment.txt'
            return run, commands, environment.read_text() if environment.exists() else ''

    def test_control_runs_without_app_and_checks_services_and_pid(self):
        run, commands, environment = self.run_probe()
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertIn('Completed 2 iterations without system_server PID change', run.stdout)
        self.assertEqual(2, commands.count('shell device_config get activity_manager max_cached_processes'))
        self.assertEqual(2, commands.count('shell cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER'))
        self.assertEqual(2, commands.count('shell cmd package query-services --brief -a android.speech.RecognitionService'))
        self.assertEqual(3, commands.count('shell pidof system_server'))
        self.assertIn('test/fingerprint', environment)
        self.assertIn('com.android.test/.RecognitionService', environment)

    def test_empty_service_query_is_valid(self):
        run, commands, environment = self.run_probe(FAKE_NO_SERVICES='yes')
        self.assertEqual(0, run.returncode, run.stdout + run.stderr)
        self.assertEqual(2, commands.count('shell cmd package query-services --brief -a android.speech.RecognitionService'))
        self.assertIn('No services found', environment)

    def test_detects_restart_not_just_command_success(self):
        run, _, _ = self.run_probe(FAKE_RESTART='yes')
        self.assertNotEqual(0, run.returncode)
        self.assertIn('PID changed from 222 to', run.stdout)
        self.assertIn('not an app test', run.stdout)

    def test_rejects_wrong_page_or_installed_app(self):
        for override, expected in (({'FAKE_PAGE': '4096'}, 'Expected page size'),
                                   ({'FAKE_APP_INSTALLED': 'yes'}, 'control is invalid')):
            with self.subTest(override=override):
                run, _, _ = self.run_probe(**override)
                self.assertNotEqual(0, run.returncode)
                self.assertIn(expected, run.stdout)

    def test_command_failure_is_not_reported_as_a_success(self):
        for override in ({'FAKE_COMMAND_FAILURE': 'yes'}, {'FAKE_QUERY_FAILURE': 'yes'},
                         {'FAKE_SERVICE_QUERY_FAILURE': 'yes'}):
            with self.subTest(override=override):
                run, _, _ = self.run_probe(**override)
                self.assertNotEqual(0, run.returncode)
                self.assertIn('failed during system-service requests', run.stdout)
                self.assertNotIn('Completed 2 iterations without', run.stdout)


if __name__ == '__main__':
    unittest.main()
