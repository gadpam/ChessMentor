from io import StringIO
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

from capture_device_events import capture, TRUNCATED


class CaptureDeviceEventsTest(unittest.TestCase):
    def test_keeps_crashes_and_backtraces_not_unrelated_chatter(self):
        source = StringIO('I Camera : routine event\n'
                          'F libc : Fatal signal 11 in system_server\n'
                          'F DEBUG : Cmdline: system_server\n'
                          'F DEBUG : #00 pc 123 /libc.so\n'
                          "I lowmemorykiller: Kill 'com.example.chessmentor'\n")
        out = StringIO()
        capture(source, out)
        self.assertNotIn('Camera', out.getvalue())
        self.assertIn('Fatal signal 11', out.getvalue())
        self.assertIn('#00 pc', out.getvalue())
        self.assertIn('lowmemorykiller', out.getvalue())

    def test_limit_is_bounded_and_does_not_stop_draining_input(self):
        source = StringIO('F DEBUG : abcdef\nF DEBUG : ghijkl\nF DEBUG : last\n')
        out = StringIO()
        capture(source, out, max_bytes=20)
        self.assertEqual('F DEBUG : abcdef\n' + TRUNCATED, out.getvalue())
        self.assertEqual('', source.read())


    def test_signal_stops_subprocess_and_flushes_capture(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            adb = root / 'adb'
            adb.write_text('#!/bin/sh\necho "Fatal signal 11 in system_server"\nexec sleep 60\n')
            adb.chmod(0o755)
            output = root / 'events.log'
            script = Path(__file__).with_name('capture_device_events.py')
            env = dict(os.environ, PATH=f'{root}:{os.environ["PATH"]}')
            process = subprocess.Popen([sys.executable, str(script), str(output)], env=env)
            try:
                deadline = time.monotonic() + 5
                while time.monotonic() < deadline:
                    if output.exists() and 'Fatal signal 11' in output.read_text():
                        break
                    time.sleep(0.02)
                self.assertIn('Fatal signal 11', output.read_text())
                process.terminate()
                self.assertEqual(0, process.wait(timeout=5))
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait()


if __name__ == '__main__':
    unittest.main()
