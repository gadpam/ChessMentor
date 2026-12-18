from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from verify_focused_device_results import GROUPS, REQUIRED_METHODS, TestReportError, verify


class FocusedDeviceResultsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / 'test.kt'
        self.source.write_text('@Test fun first() {}\n@Test fun second() {}\n', encoding='utf-8')
        self.reports = self.root / 'reports'
        self.reports.mkdir()
        self.report = self.reports / 'TEST-device.xml'
        self.group = patch.dict(GROUPS, {'sample': ('example.FocusedTest', Path('test.kt'))})
        self.group.start()
        self.addCleanup(self.group.stop)

    def write_report(self, cases, *, tests=2, skipped=0, failures=0):
        body = ''.join(f'<testcase classname="{cls}" name="{name}">{extra}</testcase>'
                       for cls, name, extra in cases)
        self.report.write_text(f'<testsuite tests="{tests}" skipped="{skipped}" failures="{failures}" errors="0">'
                               f'{body}</testsuite>', encoding='utf-8')

    def test_requires_all_methods_from_exact_class(self):
        self.write_report([('example.FocusedTest', 'first', ''), ('example.FocusedTest', 'second', '')])
        self.assertEqual(2, verify('sample', self.reports, self.root))

    def test_rejects_missing_extra_duplicate_and_wrong_class(self):
        for cases, message in (
            ([('example.FocusedTest', 'first', '')], 'methods differ'),
            ([('example.FocusedTest', 'first', ''), ('example.FocusedTest', 'other', '')], 'methods differ'),
            ([('example.FocusedTest', 'first', ''), ('example.FocusedTest', 'first', '')], 'duplicated'),
            ([('example.FocusedTest', 'first', ''), ('other.Class', 'second', '')], 'Unexpected test class'),
        ):
            with self.subTest(cases=cases):
                self.write_report(cases, tests=len(cases))
                with self.assertRaisesRegex(TestReportError, message):
                    verify('sample', self.reports, self.root)

    def test_rejects_skip_failure_missing_report_and_unsupported_source(self):
        self.write_report([('example.FocusedTest', 'first', ''),
                           ('example.FocusedTest', 'second', '<skipped/>')], skipped=1)
        with self.assertRaisesRegex(TestReportError, 'skipped'):
            verify('sample', self.reports, self.root)
        self.write_report([('example.FocusedTest', 'first', ''),
                           ('example.FocusedTest', 'second', '')], failures=1)
        with self.assertRaisesRegex(TestReportError, 'failures=1'):
            verify('sample', self.reports, self.root)
        self.report.unlink()
        with self.assertRaisesRegex(TestReportError, 'No JUnit XML'):
            verify('sample', self.reports, self.root)
        self.source.write_text('@Test fun `unsupported method`() {}', encoding='utf-8')
        with self.assertRaisesRegex(TestReportError, 'Cannot determine'):
            verify('sample', self.reports, self.root)

    def test_unknown_group_fails_closed(self):
        with self.assertRaisesRegex(TestReportError, 'Unsupported'):
            verify('not-a-group', self.reports, self.root)

    def test_required_smoke_methods_cannot_disappear_from_source(self):
        self.write_report([('example.FocusedTest', 'first', ''), ('example.FocusedTest', 'second', '')])
        with patch.dict(REQUIRED_METHODS, {'sample': {'first', 'essentialSearch'}}):
            with self.assertRaisesRegex(TestReportError, 'missing required smoke methods'):
                verify('sample', self.reports, self.root)

class FocusedScriptIntegrationTest(unittest.TestCase):
    def test_focused_library_selection(self):
        self.check_focused_selection('library')

    def test_focused_engine_selection(self):
        self.check_focused_selection('engine')

    def check_focused_selection(self, group):
        import os
        import re
        import shutil
        import subprocess

        scripts = Path(__file__).resolve().parent
        repository = scripts.parent.parent
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / '.github/scripts'
            target.mkdir(parents=True)
            for name in ('run-device-tests.sh', 'device_test_diagnostics.py', 'capture_device_events.py',
                         'verify_test_results.py', 'verify_focused_device_results.py'):
                shutil.copy(scripts / name, target / name)
            class_name, source_path = GROUPS[group]
            dest = root / source_path
            dest.parent.mkdir(parents=True)
            shutil.copy(repository / source_path, dest)
            methods = re.findall(r'@Test\s+fun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(', dest.read_text())
            cases = ''.join(f'<testcase classname="{class_name}" name="{name}"/>' for name in methods)
            fixture = root / 'fixture.xml'
            fixture.write_text(f'<testsuite tests="{len(methods)}" failures="0" errors="0">{cases}</testsuite>')
            adb = root / 'adb'
            adb.write_text('#!/bin/sh\n[ "$1" = shell ] && echo 16384\nexit 0\n')
            adb.chmod(0o755)
            gradle = root / 'gradlew'
            gradle.write_text('#!/bin/sh\nprintf "%s\\n" "$@" > gradle-args.txt\n'
                              'mkdir -p app/build/outputs/androidTest-results/connected\n'
                              'cp fixture.xml app/build/outputs/androidTest-results/connected/TEST-device.xml\n')
            gradle.chmod(0o755)
            env = dict(os.environ, PATH=f'{root}:{os.environ["PATH"]}', FOCUSED_PROBE_GROUP=group,
                       REQUIRE_16KB_PAGE_SIZE='false', REQUIRE_VERIFIED_NNUE='false')
            command = ['bash', str(target / 'run-device-tests.sh')]
            run = subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, timeout=30)
            self.assertEqual(0, run.returncode, run.stdout + run.stderr)
            self.assertIn(f'android.testInstrumentationRunnerArguments.class={class_name}',
                          (root / 'gradle-args.txt').read_text())
            self.assertIn(f'Verified all {len(methods)} tests', run.stdout)

            # The empty selection used for manual/release must not pass a class filter.
            env['FOCUSED_PROBE_GROUP'] = ''
            run = subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, timeout=30)
            self.assertEqual(0, run.returncode, run.stdout + run.stderr)
            self.assertNotIn('android.testInstrumentationRunnerArguments.class=',
                             (root / 'gradle-args.txt').read_text())
            env['FOCUSED_PROBE_GROUP'] = group
            fixture.write_text('<testsuite tests="1"><testcase classname="wrong" name="fake"/></testsuite>')
            run = subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, timeout=30)
            self.assertNotEqual(0, run.returncode)
            self.assertIn('Unexpected test class', run.stderr)
            env['FOCUSED_PROBE_GROUP'] = 'unexpected'
            (root / 'gradle-args.txt').unlink()
            run = subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, timeout=30)
            self.assertNotEqual(0, run.returncode)
            self.assertFalse((root / 'gradle-args.txt').exists())


if __name__ == '__main__':
    unittest.main()
