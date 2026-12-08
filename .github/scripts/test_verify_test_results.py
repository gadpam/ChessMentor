from pathlib import Path
import tempfile
import unittest

from verify_test_results import TestReportError, discover_reports, summarize_reports


class VerifyTestResultsTest(unittest.TestCase):
    def test_summarizes_reports_from_directory_and_requires_nonzero_tests(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "TEST-one.xml").write_text(
                '<testsuite name="one" tests="2" failures="0" errors="0"/>', encoding="utf-8"
            )
            (root / "TEST-two.xml").write_text(
                '<testsuite name="two" tests="3" failures="0" errors="0"/>', encoding="utf-8"
            )

            reports = discover_reports([root])
            summary = summarize_reports(reports)

            self.assertEqual((2, 2, 5, 0, 0, 0), (
                summary.files, summary.suites, summary.tests, summary.skipped,
                summary.failures, summary.errors
            ))

    def test_rejects_empty_directory_and_zero_test_reports(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaisesRegex(TestReportError, "No JUnit XML reports"):
                summarize_reports(discover_reports([root]))

            empty = root / "TEST-empty.xml"
            empty.write_text('<testsuite name="empty" tests="0" failures="0" errors="0"/>', encoding="utf-8")
            with self.assertRaisesRegex(TestReportError, "zero tests"):
                summarize_reports(discover_reports([root]))

            empty.write_text(
                '<testsuite name="all-skipped" tests="1" skipped="1" failures="0" errors="0"/>',
                encoding="utf-8",
            )
            with self.assertRaisesRegex(TestReportError, "all were skipped"):
                summarize_reports(discover_reports([root]))

    def test_rejects_failures_errors_malformed_xml_and_non_junit_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            report = root / "TEST-failure.xml"
            report.write_text('<testsuite tests="2" failures="1" errors="0"/>', encoding="utf-8")
            with self.assertRaisesRegex(TestReportError, "failures=1"):
                summarize_reports([report])

            report.write_text('<testsuite tests="2" failures="0" errors="1"/>', encoding="utf-8")
            with self.assertRaisesRegex(TestReportError, "errors=1"):
                summarize_reports([report])

            report.write_text("<not-xml", encoding="utf-8")
            with self.assertRaisesRegex(TestReportError, "Could not read JUnit report"):
                summarize_reports([report])

            report.write_text("<root/>", encoding="utf-8")
            with self.assertRaisesRegex(TestReportError, "no JUnit"):
                summarize_reports([report])

    def test_uses_aggregate_totals_without_double_counting_nested_suites(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = Path(tmp) / "TEST-all.xml"
            report.write_text(
                '<testsuites tests="3" failures="0" errors="0">'
                '<testsuite name="one" tests="1" failures="0" errors="0"/>'
                '<testsuite name="two" tests="2" skipped="1" failures="0" errors="0"/>'
                '</testsuites>',
                encoding="utf-8",
            )
            summary = summarize_reports([report])
            self.assertEqual(3, summary.tests)
            self.assertEqual(1, summary.skipped)
            self.assertEqual(2, summary.suites)


if __name__ == "__main__":
    unittest.main()
