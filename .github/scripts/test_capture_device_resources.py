import json
import os
import shutil
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

from capture_device_resources import capture, parse_meminfo, parse_processes, sample, summarize, timeline


class CaptureDeviceResourcesTest(unittest.TestCase):
    def test_parses_relevant_values_and_processes_without_claiming_pss(self):
        mem = parse_meminfo('MemTotal: 4000 kB\nMemAvailable: 1234 kB\nSwapFree: 200 kB\n'
                            'Cached: 300 kB\nMemFree: invalid kB\n')
        self.assertEqual({'MemTotal': 4000, 'MemAvailable': 1234, 'SwapFree': 200}, mem)
        ps = parse_processes('PID RSS NAME\n12 200 system_server\n13 350 com.example.chessmentor\n'
                             '14 25 com.example.chessmentor.test\n15 500 unrelated\n'
                             '16 - com.google.android.gms\n17 80 com.google.android.gms:persistent\n')
        self.assertEqual([12, 13, 14, 17], [p['pid'] for p in ps])
        self.assertEqual(350, ps[1]['rss_kb'])

    @patch('capture_device_resources.adb_output')
    def test_sample_reports_missing_or_failed_device_data(self, adb):
        adb.side_effect = ['MemAvailable: 200 kB\n', 'PID RSS NAME\n5 40 system_server\n']
        result = sample()
        self.assertEqual(200, result['device_mem_kb']['MemAvailable'])
        self.assertEqual([], result['errors'])
        adb.side_effect = [RuntimeError('offline'), 'PID RSS NAME\n']
        result = sample()
        self.assertEqual({}, result['device_mem_kb'])
        self.assertIn('device_meminfo_unavailable', result['errors'])
        self.assertIn('system_server_not_observed', result['errors'])

    @patch('capture_device_resources.sample')
    def test_bounded_capture_and_summary(self, take_sample):
        take_sample.side_effect = [
            {'host_mem_kb': {'MemAvailable': 1000}, 'device_mem_kb': {'MemAvailable': 600, 'SwapFree': 80},
             'processes': [{'pid': 5, 'name': 'system_server', 'rss_kb': 200},
                           {'pid': 6, 'name': 'com.example.chessmentor', 'rss_kb': 300}], 'errors': []},
            {'host_mem_kb': {'MemAvailable': 900}, 'device_mem_kb': {'MemAvailable': 400, 'SwapFree': 50},
             'processes': [{'pid': 5, 'name': 'system_server', 'rss_kb': 210},
                           {'pid': 6, 'name': 'com.example.chessmentor', 'rss_kb': 500},
                           {'pid': 7, 'name': 'com.example.chessmentor.test', 'rss_kb': 90}], 'errors': []},
        ]
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'samples.jsonl'
            self.assertFalse(capture(path, threading.Event(), interval=0, max_samples=2))
            summary, warning = summarize(path)
            self.assertIsNone(warning)
            self.assertIn('device MemAvailable min=400 kB', summary)
            self.assertIn('device SwapFree min=50 kB', summary)
            self.assertIn('app RSS max=500 kB', summary)
            self.assertIn('test RSS max=90 kB', summary)
            self.assertIn('system_server PIDs=[5]', summary)
            self.assertIn('not peaks or PSS', summary)

    def test_summary_never_turns_missing_data_into_zero(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'samples.jsonl'
            path.write_text(json.dumps({'host_mem_kb': {}, 'device_mem_kb': {}, 'processes': [],
                                        'errors': ['device_meminfo_unavailable']}) + '\n')
            summary, warning = summarize(path)
            self.assertIn('device MemAvailable min=unknown', summary)
            self.assertIn('1/1 samples', warning)
            path.write_text('')
            with self.assertRaisesRegex(ValueError, 'No resource samples'):
                summarize(path)

    def test_timeline_is_bounded_and_retains_endpoints_and_extremes(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'samples.jsonl'
            records = []
            for i in range(100):
                records.append({'timestamp_utc': f'time-{i}', 'elapsed_seconds': i,
                                'device_mem_kb': {'MemAvailable': 1 if i == 37 else 100, 'SwapFree': 90},
                                'processes': [{'name': 'com.example.chessmentor', 'pid': 10,
                                               'rss_kb': 999 if i == 42 else 20}], 'errors': []})
            path.write_text(''.join(json.dumps(record) + '\n' for record in records))
            chunks = timeline(path, limit=6)
            self.assertLessEqual(len(chunks), 2)  # six uniform points plus two extremes
            rendered = ' | '.join(chunks)
            for marker in ('time-0 ', 'time-99 ', 'time-37 ', 'time-42 ', 'app=10:999'):
                self.assertIn(marker, rendered)
            self.assertIn('system=?', rendered)

    def test_real_sampler_flushes_and_stops_on_sigterm(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            adb = root / 'adb'
            adb.write_text('#!/bin/sh\ncase "$*" in\n'
                           '"shell cat /proc/meminfo") printf "MemAvailable: 200 kB\\nSwapFree: 30 kB\\n";;\n'
                           '"shell ps -A -o PID,RSS,NAME") printf "PID RSS NAME\\n5 40 system_server\\n";;\n'
                           'esac\n')
            adb.chmod(0o755)
            output = root / 'samples.jsonl'
            script = Path(__file__).with_name('capture_device_resources.py')
            env = dict(os.environ, PATH=f'{root}:{os.environ["PATH"]}')
            process = subprocess.Popen([sys.executable, str(script), 'capture', str(output)], env=env)
            try:
                deadline = time.monotonic() + 5
                while time.monotonic() < deadline:
                    if output.exists() and output.stat().st_size:
                        break
                    time.sleep(0.02)
                self.assertTrue(output.exists() and output.stat().st_size)
                process.terminate()
                self.assertEqual(0, process.wait(timeout=5))
                summary, warning = summarize(output)
                self.assertIn('device MemAvailable min=200 kB', summary)
                self.assertIsNone(warning)
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait()


    def test_workflow_only_enables_profiling_for_explicit_manual_run(self):
        workflow = Path(__file__).resolve().parents[1] / 'workflows/android-ci.yml'
        text = workflow.read_text(encoding='utf-8')
        self.assertIn('resource_probe:', text)
        self.assertEqual(1, text.count('RESOURCE_PROFILE_ENABLED:'))
        section = text.split('  page-size-16kb-smoke:', 1)[1]
        self.assertIn("RESOURCE_PROFILE_ENABLED: ${{ github.event_name == 'workflow_dispatch' && inputs.resource_probe }}", section)

    def test_device_script_profile_keeps_original_test_status(self):
        scripts = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / '.github/scripts'
            target.mkdir(parents=True)
            for name in ('run-device-tests.sh', 'device_test_diagnostics.py', 'capture_device_events.py',
                         'capture_device_resources.py', 'verify_test_results.py'):
                shutil.copy(scripts / name, target / name)
            adb = root / 'adb'
            adb.write_text('#!/bin/sh\ncase "$*" in\n'
                           '"shell getconf PAGE_SIZE") echo 16384;;\n'
                           '"shell getprop ro.build.fingerprint") echo fake-fingerprint;;\n'
                           '"shell cat /proc/meminfo") printf "MemAvailable: 200 kB\\nSwapFree: 30 kB\\n";;\n'
                           '"shell ps -A -o PID,RSS,NAME") printf "PID RSS NAME\\n5 40 system_server\\n";;\n'
                           'esac\nexit 0\n')
            adb.chmod(0o755)
            (root / 'wait_for_sample.py').write_text(
                'import pathlib,time\n'
                'p=pathlib.Path("app/build/outputs/androidTest-results/resource-samples.jsonl")\n'
                'deadline=time.monotonic()+5\n'
                'while time.monotonic()<deadline and (not p.exists() or p.stat().st_size==0):\n'
                '    time.sleep(0.02)\n'
            )
            gradle = root / 'gradlew'
            gradle.write_text('#!/bin/sh\npython3 wait_for_sample.py\n'
                              'mkdir -p app/build/outputs/androidTest-results/connected\n'
                              "echo '<testsuite tests=\"1\" failures=\"0\" errors=\"0\"/>' > app/build/outputs/androidTest-results/connected/TEST-ok.xml\n"
                              'exit "${FAKE_GRADLE_STATUS:-0}"\n')
            gradle.chmod(0o755)
            env = dict(os.environ, PATH=f'{root}:{os.environ["PATH"]}', RESOURCE_PROFILE_ENABLED='true',
                       REQUIRE_16KB_PAGE_SIZE='false', REQUIRE_VERIFIED_NNUE='false')
            command = ['bash', str(target / 'run-device-tests.sh')]
            for code in (0, 7):
                env['FAKE_GRADLE_STATUS'] = str(code)
                run = subprocess.run(command, cwd=root, env=env, capture_output=True, text=True, timeout=20)
                self.assertEqual(code, run.returncode, run.stdout + run.stderr)
                self.assertIn('ResourceProfile::Samples=', run.stdout)
                self.assertIn('device MemAvailable min=200 kB', run.stdout)



if __name__ == '__main__':
    unittest.main()
