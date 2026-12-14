#!/usr/bin/env python3
"""Expose bounded, actionable device-test diagnostics in CI annotations.

Artifacts remain the source for full logs; these excerpts do not determine whether
an instrumentation run passed or why a process died.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import xml.etree.ElementTree as ET


def annotation(title: str, message: str) -> str:
    # Escape GitHub workflow commands, and bound each annotation independently.
    message = message[:1800].replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')
    return f'::error title={title}::{message}'


def report_diagnostics(directory: Path) -> list[str]:
    reports = sorted(directory.rglob('TEST-*.xml')) if directory.exists() else []
    if not reports:
        return [annotation('AndroidDeviceTest', 'No JUnit device reports found.')]
    result = []
    for report in reports:
        try:
            root = ET.parse(report).getroot()
        except (ET.ParseError, OSError) as exc:
            result.append(annotation('AndroidDeviceTest', f'Cannot read {report}: {exc}'))
            continue
        for case in root.iter('testcase'):
            for problem in list(case.findall('failure')) + list(case.findall('error')):
                # AGP reports may use the message attribute, element text, or both.
                attribute = (problem.get('message') or '').strip()
                body = ''.join(problem.itertext()).strip()
                parts = [attribute] if attribute else []
                if body and body != attribute:
                    parts.append(body)
                detail = '\n'.join(parts) or '(no failure detail in XML; inspect instrumentation and logcat)'
                name = f"{case.get('classname', '?')}.{case.get('name', '?')}"
                result.append(annotation('AndroidDeviceTest', f'{name}: {detail}'))
    if not result:
        result.append(annotation('AndroidDeviceTest', 'JUnit reports contain no failure or error details; inspect instrumentation and logcat.'))
    return result[:15]


# Avoid broad words like "libc" or "linker" which include ordinary loader chatter.
LOGCAT_CRASH = re.compile(r'FATAL EXCEPTION|Fatal signal \d+|Process com\.example\.chessmentor(?::[\w.]+)? \(pid \d+\) has died|Process: com\.example\.chessmentor|AndroidRuntime:.*(?:Exception|Error)|tombstoned.*received crash request', re.I)
MEMORY_KILL = re.compile(r'(?:lmkd|lowmemorykiller|ActivityManager).*\b(?:kill|killing|killed)\b.*(?:com\.example\.chessmentor|system_server)', re.I)
GRADLE_FAILURE = re.compile(r'INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|INSTRUMENTATION_STATUS: (?:stack|shortMsg|longMsg)|TestRunner.*(?:failed|error|crash)|Process crashed|Process .* crashed|Test run failed|Test failed to run|Unable to find instrumentation|device .*offline', re.I)


def log_diagnostics(path: Path, pattern: re.Pattern[str], title: str, limit: int = 10) -> list[str]:
    if not path.is_file():
        return []
    try:
        lines = path.read_text(encoding='utf-8', errors='replace').splitlines()
    except OSError as exc:
        return [annotation(title, f'Cannot read {path}: {exc}')]
    # Prefer the most recent events and keep each line separate to prevent one
    # noisy line from truncating unrelated crashes.
    matches = [line.strip() for line in lines if pattern.search(line)]
    return [annotation(title, line) for line in matches[-limit:]]


def native_backtraces(path: Path) -> list[str]:
    """Extract bounded DEBUG tombstone excerpts for our app or system_server.

    Logcat may have no tombstone, or the relevant buffer may have wrapped. The
    absence of an excerpt is not evidence that no native crash occurred.
    """
    if not path.is_file():
        return []
    try:
        lines = path.read_text(encoding='utf-8', errors='replace').splitlines()
    except OSError as exc:
        return [annotation('NativeBacktrace', f'Cannot read {path}: {exc}')]
    debug = re.compile(r'\bDEBUG\s*:')
    cmdline = re.compile(r'Cmdline:\s*(?:com\.example\.chessmentor(?::[\w.]+)?|system_server)(?:\s|$)')
    frame = re.compile(r'#\d+\s+pc\s')
    starts = [i for i, line in enumerate(lines) if debug.search(line) and cmdline.search(line)]
    result = []
    for start in starts[-2:]:
        excerpt = [lines[start].strip()]
        for line in lines[start + 1:start + 160]:
            if not debug.search(line):
                continue
            if 'Cmdline:' in line:
                break
            if frame.search(line) or any(token in line for token in ('signal ', 'Abort message:', 'backtrace:')):
                excerpt.append(line.strip())
        # Separate chunks avoid truncating the whole trace at the annotation limit.
        for offset in range(0, min(len(excerpt), 25), 5):
            result.append(annotation('NativeBacktrace', '\n'.join(excerpt[offset:offset + 5])))
    return result


def exit_info_diagnostics(path: Path) -> list[str]:
    """Report bounded app exit history, without attributing an exit to this run."""
    if not path.is_file():
        return []
    try:
        lines = path.read_text(encoding='utf-8', errors='replace').splitlines()
    except OSError as exc:
        return [annotation('AppExitHistory', f'Cannot read {path}: {exc}')]
    # New Android versions print ApplicationExitInfo records; older versions may
    # print help or an empty response. Never treat absence as a cause or success.
    records = [line.strip() for line in lines
               if re.search(r'ApplicationExitInfo\s*#|\b(?:timestamp|reason|description)\s*=', line, re.I)]
    if not records:
        return []
    return [annotation('AppExitHistory',
                       'Historical app exit info; correlate timestamps before assigning a cause: ' + line)
            for line in records[:12]]


def gradle_failure_context(path: Path) -> list[str]:
    if not path.is_file():
        return []
    try:
        lines = path.read_text(encoding='utf-8', errors='replace').splitlines()
    except OSError as exc:
        return [annotation('DeviceGradleFailure', f'Cannot read {path}: {exc}')]
    starts = [i for i, line in enumerate(lines) if line.strip() == '* What went wrong:']
    result = []
    for start in starts[-3:]:
        excerpt = []
        for line in lines[start + 1:start + 13]:
            if line.startswith('* Try:') or line.startswith('* Exception is:'):
                break
            if line.strip():
                excerpt.append(line.strip())
        if excerpt:
            result.append(annotation('DeviceGradleFailure', '\n'.join(excerpt)))
    # Long dependency trees can put the actual rate-limit response beyond the
    # bounded "What went wrong" excerpt. Preserve a few distinct occurrences.
    rate_limits = dict.fromkeys(line.strip() for line in lines
                                if 'Received status code 429 from server' in line)
    for line in list(rate_limits)[-3:]:
        result.append(annotation('GradleRateLimit', line))
    return result


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('--reports', type=Path, required=True)
    parser.add_argument('--gradle-log', type=Path, required=True)
    parser.add_argument('--logcat', type=Path, required=True)
    parser.add_argument('--exit-info', type=Path)
    args = parser.parse_args()
    for line in (report_diagnostics(args.reports)
                 + gradle_failure_context(args.gradle_log)
                 + log_diagnostics(args.gradle_log, GRADLE_FAILURE, 'InstrumentationFailure')
                 + log_diagnostics(args.logcat, LOGCAT_CRASH, 'RuntimeCrash')
                 + native_backtraces(args.logcat)
                 + log_diagnostics(args.logcat, MEMORY_KILL, 'MemoryKill')
                 + (exit_info_diagnostics(args.exit_info) if args.exit_info else [])):
        print(line)


if __name__ == '__main__':
    main()
