from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest

from device_test_diagnostics import (
    GRADLE_FAILURE, LOGCAT_CRASH, LOGCAT_SIGNAL, annotation, gradle_failure_context, log_diagnostics,
    native_backtraces, report_diagnostics, exit_info_diagnostics, MEMORY_KILL,
)


class DeviceDiagnosticsTest(unittest.TestCase):
    def test_failure_attributes_text_whitespace_and_missing_details(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'TEST-device.xml').write_text(
                '<testsuite><testcase classname="C" name="attribute">'
                '<failure message="actual failure 100%">  </failure></testcase>'
                '<testcase classname="C" name="body"><error message="error type">'
                'stack line 1\nstack line 2</error></testcase>'
                '<testcase classname="C" name="empty"><failure/></testcase></testsuite>',
                encoding='utf-8',
            )
            output = report_diagnostics(root)
            self.assertEqual(3, len(output))
            self.assertIn('C.attribute: actual failure 100%25', output[0])
            self.assertIn('error type%0Astack line 1%0Astack line 2', output[1])
            self.assertIn('no failure detail in XML', output[2])

    def test_missing_malformed_and_nonfailure_reports_are_reported(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.assertIn('No JUnit', report_diagnostics(root)[0])
            (root / 'TEST-a.xml').write_text('<bad', encoding='utf-8')
            (root / 'TEST-b.xml').write_text('<testsuite/>', encoding='utf-8')
            self.assertIn('Cannot read', report_diagnostics(root)[0])
            (root / 'TEST-a.xml').unlink()
            self.assertIn('no failure or error details', report_diagnostics(root)[0])

    def test_focused_log_lines_are_independent_and_bounded(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'log.txt'
            path.write_text('nativeloader: libc.so linker ok\n'
                            'ActivityManager: Process com.android.settings (pid 12) has died: cch+75\n'
                            "init: Created socket '/dev/socket/tombstoned_crash'\n"
                            'Fatal signal 11 in system_server\n'
                            'ActivityManager: Process com.example.chessmentor (pid 34) has died\n'
                            'FATAL EXCEPTION: worker\n'
                            'Test run failed: process crashed\n', encoding='utf-8')
            crash = log_diagnostics(path, LOGCAT_CRASH, 'RuntimeCrash')
            self.assertEqual(2, len(crash))
            self.assertIn('com.example.chessmentor', crash[0])
            self.assertIn('system_server', log_diagnostics(path, LOGCAT_SIGNAL, 'FatalSignal')[0])
            self.assertEqual(1, len(log_diagnostics(path, GRADLE_FAILURE, 'InstrumentationFailure')))
            self.assertLess(len(annotation('Test', 'x' * 3000)), 2000)

    def test_native_backtrace_is_filtered_bounded_and_not_assumed_present(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'logcat'
            path.write_text('01 F DEBUG : Cmdline: com.other.app\n'
                            '01 F DEBUG : #00 pc 00 /unrelated.so\n'
                            '01 F DEBUG : Cmdline: com.example.chessmentor\n'
                            '01 F DEBUG : signal 11 (SIGSEGV)\n'
                            '01 F DEBUG : backtrace:\n'
                            '01 F DEBUG : #00 pc 123 /libstockfish-lib.so\n'
                            '01 F DEBUG : #01 pc 456 /libc.so\n'
                            '01 F DEBUG : Cmdline: another.app\n'
                            '01 F DEBUG : #00 pc 00 /not-ours.so\n', encoding='utf-8')
            output = native_backtraces(path)
            self.assertEqual(1, len(output))
            self.assertIn('/libstockfish-lib.so', output[0])
            self.assertNotIn('/not-ours.so', output[0])
            self.assertNotIn('/unrelated.so', output[0])
            self.assertEqual([], native_backtraces(Path(tmp) / 'missing'))

    def test_exit_history_and_memory_kill_are_bounded_and_not_attributed(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / 'exit-info'
            path.write_text('ApplicationExitInfo #0:\n'
                            ' timestamp=2026-01-01 reason=3 (LOW_MEMORY) description=low memory\n'
                            'ApplicationExitInfo #1: reason=4 (CRASH)\n', encoding='utf-8')
            output = exit_info_diagnostics(path)
            self.assertTrue(any('LOW_MEMORY' in line for line in output))
            self.assertTrue(all('Historical app exit info' in line for line in output))
            path.write_text('Unknown command: exit-info\n', encoding='utf-8')
            self.assertEqual([], exit_info_diagnostics(path))
            self.assertEqual([], exit_info_diagnostics(root / 'missing'))
            path.write_text("lmkd: Kill 'com.example.chessmentor' (42), reason=low memory\n"
                            "lmkd: Kill 'com.other' (43)\n"
                            "ActivityManager: Killing 12:com.example.chessmentor/u0a1: stop due to finished inst\n"
                            "ActivityManager: Killing 13:com.example.chessmentor/u0a1: low memory\n", encoding='utf-8')
            output = log_diagnostics(path, MEMORY_KILL, 'MemoryKill')
            self.assertEqual(2, len(output))
            self.assertIn('com.example.chessmentor', output[0])
            self.assertNotIn('finished inst', ' '.join(output))

    def test_gradle_failure_context_includes_reason_not_stack_trace(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'device-test.log'
            path.write_text('FAILURE: Build failed with an exception.\n\n'
                            '* What went wrong:\nExecution failed for task test.\n'
                            '> adb failed: device offline\n\n* Try:\nRun with --info\n', encoding='utf-8')
            context = gradle_failure_context(path)
            self.assertEqual(1, len(context))
            self.assertIn('adb failed: device offline', context[0])
            self.assertNotIn('Run with --info', context[0])
            self.assertEqual([], gradle_failure_context(Path(tmp) / 'missing'))

    def test_gradle_rate_limit_is_visible_beyond_bounded_failure_excerpt(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'gradle.log'
            path.write_text('* What went wrong:\n' + ('dependency tree\n' * 20) +
                            "> Could not GET 'https://repo.example/junit.pom'. "
                            'Received status code 429 from server: Too Many Requests\n'
                            '* Try:\n', encoding='utf-8')
            output = gradle_failure_context(path)
            self.assertEqual(2, len(output))
            self.assertIn('GradleRateLimit', output[1])
            self.assertIn('429', output[1])

    def test_shell_keeps_gradle_failure_and_emits_diagnostics(self):
        scripts = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / '.github/scripts'
            target.mkdir(parents=True)
            for name in ('run-device-tests.sh', 'device_test_diagnostics.py', 'capture_device_events.py'):
                shutil.copy(scripts / name, target / name)
            bindir = root / 'bin'
            bindir.mkdir()
            adb = bindir / 'adb'
            adb.write_text('#!/bin/sh\n'
                           'case "$1" in logcat) echo "Fatal signal 11 in system_server";; '
                           'shell) if [ \"$2\" = dumpsys ]; then echo \"ApplicationExitInfo #0: reason=3 (LOW_MEMORY)\"; elif [ \"$2\" = getprop ]; then echo \"fake/fingerprint\"; else echo 16384; fi;; devices) echo devices;; esac\n', encoding='utf-8')
            adb.chmod(0o755)
            gradle = root / 'gradlew'
            gradle.write_text('#!/bin/sh\n'
                              'mkdir -p app/build/outputs/androidTest-results/connected\n'
                              'echo \'<testsuite><testcase classname="C" name="t">'
                              '<failure message="real failure"> </failure></testcase></testsuite>\' '
                              '> app/build/outputs/androidTest-results/connected/TEST-fail.xml\n'
                              'echo "Test run failed: process crashed"\nexit 7\n', encoding='utf-8')
            gradle.chmod(0o755)
            env = dict(os.environ, PATH=f'{bindir}:{os.environ["PATH"]}', REQUIRE_16KB_PAGE_SIZE='true',
                       REQUIRE_VERIFIED_NNUE='false')
            run = subprocess.run(['bash', str(target / 'run-device-tests.sh')], cwd=root,
                                 env=env, capture_output=True, text=True, check=False)
            self.assertEqual(7, run.returncode, run.stdout + run.stderr)
            self.assertIn('during instrumentation', run.stdout)
            self.assertIn('AndroidImage::System build: fake/fingerprint', run.stdout)
            self.assertIn('C.t: real failure', run.stdout)
            self.assertIn('FatalSignal::Fatal signal 11', run.stdout)
            self.assertIn('InstrumentationFailure::Test run failed', run.stdout)
            self.assertIn('AppExitHistory::Historical app exit info', run.stdout)
            self.assertTrue((root / 'app/build/outputs/androidTest-results/app-exit-info.txt').is_file())
            self.assertIn('Host memory', (root / 'app/build/outputs/androidTest-results/memory-before.txt').read_text())
            self.assertIn('Android memory', (root / 'app/build/outputs/androidTest-results/memory-after-failure.txt').read_text())
            self.assertTrue((root / 'app/build/outputs/androidTest-results/device-test.log').is_file())

    def test_successful_gradle_still_requires_valid_junit_reports(self):
        scripts = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / '.github/scripts'
            target.mkdir(parents=True)
            for name in ('run-device-tests.sh', 'device_test_diagnostics.py', 'capture_device_events.py', 'verify_test_results.py'):
                shutil.copy(scripts / name, target / name)
            bindir = root / 'bin'
            bindir.mkdir()
            adb = bindir / 'adb'
            adb.write_text('#!/bin/sh\nexit 0\n', encoding='utf-8')
            adb.chmod(0o755)
            gradle = root / 'gradlew'
            gradle.write_text('#!/bin/sh\nexit 0\n', encoding='utf-8')
            gradle.chmod(0o755)
            env = dict(os.environ, PATH=f'{bindir}:{os.environ["PATH"]}', REQUIRE_16KB_PAGE_SIZE='false',
                       REQUIRE_VERIFIED_NNUE='false')
            command = ['bash', str(target / 'run-device-tests.sh')]
            missing = subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, check=False)
            self.assertNotEqual(0, missing.returncode)
            self.assertIn('during JUnit result verification', missing.stdout)
            reports = root / 'app/build/outputs/androidTest-results/connected'
            reports.mkdir(parents=True)
            (reports / 'TEST-ok.xml').write_text('<testsuite tests="1" failures="0" errors="0"/>', encoding='utf-8')
            passed = subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, check=False)
            self.assertEqual(0, passed.returncode, passed.stdout + passed.stderr)

    def test_shell_page_size_failure_remains_failure(self):
        scripts = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / '.github/scripts'
            target.mkdir(parents=True)
            for name in ('run-device-tests.sh', 'device_test_diagnostics.py', 'capture_device_events.py'):
                shutil.copy(scripts / name, target / name)
            bindir = root / 'bin'
            bindir.mkdir()
            adb = bindir / 'adb'
            adb.write_text('#!/bin/sh\n[ "$1" = shell ] && echo 4096\nexit 0\n', encoding='utf-8')
            adb.chmod(0o755)
            env = dict(os.environ, PATH=f'{bindir}:{os.environ["PATH"]}', REQUIRE_16KB_PAGE_SIZE='true')
            run = subprocess.run(['bash', str(target / 'run-device-tests.sh')], cwd=root,
                                 env=env, capture_output=True, text=True, check=False)
            self.assertNotEqual(0, run.returncode)
            self.assertIn('during page-size verification', run.stdout)
            self.assertIn('Expected a 16 KB page-size device', run.stdout)


if __name__ == '__main__':
    unittest.main()
