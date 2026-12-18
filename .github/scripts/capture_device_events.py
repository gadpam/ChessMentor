#!/usr/bin/env python3
"""Capture bounded crash-related logcat events while device tests are running.

The regular post-failure logcat dump is still collected separately. This
stream can preserve the initial crash when later errors wrap the device buffer.
"""
from __future__ import annotations

import re
import signal
import subprocess
import sys
from pathlib import Path
from typing import TextIO

MAX_BYTES = 8 * 1024 * 1024
TRUNCATED = '[device event capture truncated: size limit reached]\n'
EVENT = re.compile(
    r'Fatal signal \d+|FATAL EXCEPTION|\b(?:DEBUG|tombstoned|lmkd|lowmemorykiller|AndroidRuntime)\s*:'
    r'|(?:system_server|com\.example\.chessmentor).*\b(?:has died|killed|killing|crash)\b',
    re.I,
)


def capture(source: TextIO, destination: TextIO, max_bytes: int = MAX_BYTES) -> None:
    written = 0
    truncated = False
    for line in source:
        if not EVENT.search(line):
            continue
        encoded_size = len(line.encode('utf-8'))
        if written + encoded_size > max_bytes:
            if not truncated:
                destination.write(TRUNCATED)
                destination.flush()
                truncated = True
            continue
        if not truncated:
            destination.write(line)
            destination.flush()
            written += encoded_size


def main() -> int:
    if len(sys.argv) != 2:
        print('Usage: capture_device_events.py OUTPUT', file=sys.stderr)
        return 2
    path = Path(sys.argv[1])
    with path.open('w', encoding='utf-8') as output:
        try:
            process = subprocess.Popen(
                ['adb', 'logcat', '-b', 'all', '-v', 'threadtime'],
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                text=True, encoding='utf-8', errors='replace',
            )
        except OSError as error:
            print(f'Cannot start live logcat capture: {error}', file=sys.stderr)
            return 1

        def stop(_signum: int, _frame: object) -> None:
            if process.poll() is None:
                try:
                    process.terminate()
                except ProcessLookupError:
                    pass

        signal.signal(signal.SIGTERM, stop)
        signal.signal(signal.SIGINT, stop)
        assert process.stdout is not None
        try:
            with process.stdout:
                capture(process.stdout, output)
        finally:
            stop(0, None)
            process.wait()
    return 0


if __name__ == '__main__':
    sys.exit(main())
