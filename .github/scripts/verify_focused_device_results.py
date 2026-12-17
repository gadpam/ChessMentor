#!/usr/bin/env python3
"""Fail closed unless a focused diagnostic ran every test of its chosen class."""
from __future__ import annotations

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from verify_test_results import TestReportError, discover_reports, summarize_reports

GROUPS = {
    'library': (
        'com.example.chessmentor.presentation.ui.LibrarySearchTest',
        Path('app/src/androidTest/java/com/example/chessmentor/presentation/ui/LibrarySearchTest.kt'),
    ),
    'engine': (
        'com.example.chessmentor.data.engine.StockfishSearchTest',
        Path('app/src/androidTest/java/com/example/chessmentor/data/engine/StockfishSearchTest.kt'),
    ),
}

# These are the minimum runtime promises of the 16 KB PR smoke. Requiring
# named cases prevents an accidentally emptied or unrelated class going green.
REQUIRED_METHODS = {
    'engine': {'analysisAndMoveEvaluationFinishInTheAndroidProcess',
               'stopDuringSearchDoesNotReturnTruncatedResult'},
}


def verify(group: str, report_dir: Path, root: Path = Path('.')) -> int:
    if group not in GROUPS:
        raise TestReportError(f'Unsupported focused diagnostic group: {group}')
    expected_class, source_path = GROUPS[group]
    try:
        source = (root / source_path).read_text(encoding='utf-8')
    except OSError as exc:
        raise TestReportError(f'Cannot read focused test source: {exc}') from exc
    markers = re.findall(r'@Test\b', source)
    methods = re.findall(r'@Test\s+fun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(', source)
    if not markers or len(markers) != len(methods) or len(set(methods)) != len(methods):
        raise TestReportError('Cannot determine every focused test method from the source')
    missing_required = REQUIRED_METHODS.get(group, set()) - set(methods)
    if missing_required:
        raise TestReportError(f'Focused source is missing required smoke methods: {sorted(missing_required)}')
    reports = discover_reports([report_dir])
    summary = summarize_reports(reports)
    cases: list[str] = []
    try:
        for report in reports:
            for case in ET.parse(report).getroot().iter('testcase'):
                if case.get('classname') != expected_class:
                    raise TestReportError(f'Unexpected test class in focused diagnostic: {case.get("classname")}')
                name = case.get('name')
                if not name or case.find('skipped') is not None:
                    raise TestReportError('Focused diagnostic has an unnamed or skipped test')
                cases.append(name)
    except (ET.ParseError, OSError) as exc:
        raise TestReportError(f'Cannot read focused test report: {exc}') from exc
    if summary.skipped or summary.tests != len(cases) or len(cases) != len(set(cases)):
        raise TestReportError('Focused test count is inconsistent, duplicated, or skipped')
    if set(cases) != set(methods):
        raise TestReportError(f'Focused test methods differ: missing={sorted(set(methods) - set(cases))}, '
                              f'unexpected={sorted(set(cases) - set(methods))}')
    return len(cases)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('group', choices=sorted(GROUPS))
    parser.add_argument('report_dir', type=Path)
    args = parser.parse_args()
    try:
        count = verify(args.group, args.report_dir)
    except TestReportError as exc:
        print(f'::error title=FocusedProbe::{exc}', file=sys.stderr)
        return 1
    print(f'::notice title=FocusedProbe::Verified all {count} tests in {GROUPS[args.group][0]}; no skips')
    return 0


if __name__ == '__main__':
    sys.exit(main())
