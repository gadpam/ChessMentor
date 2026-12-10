#!/usr/bin/env python3
"""Validate Gradle/JUnit XML reports and fail closed on missing or empty test runs."""
from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Iterable


class TestReportError(ValueError):
    """Raised when reports are missing, malformed, or indicate a failed suite."""


@dataclass(frozen=True)
class TestSummary:
    files: int
    suites: int
    tests: int
    skipped: int
    failures: int
    errors: int

    @property
    def executed(self) -> int:
        return self.tests - self.skipped


def discover_reports(paths: Iterable[Path]) -> list[Path]:
    reports: set[Path] = set()
    for path in paths:
        if path.is_dir():
            reports.update(p for p in path.rglob("*.xml") if p.is_file())
        elif path.is_file() and path.suffix.lower() == ".xml":
            reports.add(path)
    return sorted(reports)


def _integer_attribute(element: ET.Element, name: str, path: Path) -> int:
    value = element.attrib.get(name, "0")
    try:
        parsed = int(value)
    except ValueError as exc:
        raise TestReportError(f"{path}: invalid JUnit {name} value {value!r}") from exc
    if parsed < 0:
        raise TestReportError(f"{path}: negative JUnit {name} value {parsed}")
    return parsed


def summarize_reports(report_files: Iterable[Path]) -> TestSummary:
    files = list(report_files)
    if not files:
        raise TestReportError("No JUnit XML reports found; refusing to pass an empty test run")

    suite_count = tests = skipped = failures = errors = 0
    for path in files:
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError) as exc:
            raise TestReportError(f"Could not read JUnit report {path}: {exc}") from exc

        # Gradle usually emits one <testsuite> per XML file. Also accept a
        # <testsuites> aggregate and use its totals to avoid double-counting children.
        if root.tag.rsplit("}", 1)[-1] == "testsuites":
            suites = root.findall("testsuite")
            suite_count += len(suites) or 1
            for attribute in ("tests", "skipped", "failures", "errors"):
                if attribute in root.attrib:
                    value = _integer_attribute(root, attribute, path)
                else:
                    value = sum(_integer_attribute(suite, attribute, path) for suite in suites)
                if attribute == "tests":
                    tests += value
                elif attribute == "skipped":
                    skipped += value
                elif attribute == "failures":
                    failures += value
                else:
                    errors += value
            continue

        suites = [root] if root.tag.rsplit("}", 1)[-1] == "testsuite" else [
            node for node in root.iter() if node.tag.rsplit("}", 1)[-1] == "testsuite"
        ]
        if not suites:
            raise TestReportError(f"{path}: no JUnit <testsuite> element")
        suite_count += len(suites)
        for suite in suites:
            tests += _integer_attribute(suite, "tests", path)
            skipped += _integer_attribute(suite, "skipped", path)
            failures += _integer_attribute(suite, "failures", path)
            errors += _integer_attribute(suite, "errors", path)

    if tests == 0:
        raise TestReportError(f"JUnit reports were found ({len(files)} file(s)), but contain zero tests")
    if skipped > tests:
        raise TestReportError(f"JUnit reports have skipped={skipped} greater than tests={tests}")
    if tests == skipped:
        raise TestReportError(f"JUnit reports contain {tests} test(s), but all were skipped")
    if failures or errors:
        raise TestReportError(
            f"JUnit reports contain failures={failures}, errors={errors} across {tests} test(s)"
        )
    return TestSummary(len(files), suite_count, tests, skipped, failures, errors)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", nargs="+", type=Path, help="JUnit XML files and/or report directories")
    args = parser.parse_args(argv)

    try:
        reports = discover_reports(args.paths)
        summary = summarize_reports(reports)
    except TestReportError as exc:
        print(f"::error title=JUnitReports::{exc}", file=sys.stderr)
        return 1

    print(
        f"::notice title=JUnitReports::Executed {summary.executed}/{summary.tests} tests "
        f"({summary.skipped} skipped) across {summary.suites} suite(s) "
        f"in {summary.files} report file(s)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
