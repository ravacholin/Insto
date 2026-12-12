#!/usr/bin/env python3
"""Tests for scripts/summarize-android-tests.py: reports left by an earlier run are not this run's results.
Run: python3 -I scripts/test-summarize-android-tests.py"""
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent / "summarize-android-tests.py"
REPORT = '<testsuite><testcase classname="com.example.FooTest" name="works"/></testsuite>'


def summarize(reports, *options):
    return subprocess.run([sys.executable, "-I", str(SCRIPT), *options, "T", "success", "/dev/null", str(reports)],
                          capture_output=True, text=True)


class NewerThanTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.reports = self.root / "results"
        self.reports.mkdir()
        self.start = self.root / "start"

    def tearDown(self):
        self.directory.cleanup()

    def test_an_old_report_is_not_counted(self):
        old = self.reports / "TEST-com.example.FooTest.xml"
        old.write_text(REPORT)
        past = time.time() - 3600
        os.utime(old, (past, past))
        self.start.touch()
        result = summarize(self.reports, "--newer-than", str(self.start))
        self.assertIn("No test results were produced", result.stdout)
        self.assertNotIn("All passed", result.stdout)

    def test_a_report_of_this_run_is_counted(self):
        self.start.touch()
        past = time.time() - 3600
        os.utime(self.start, (past, past))
        (self.reports / "TEST-com.example.FooTest.xml").write_text(REPORT)
        result = summarize(self.reports, "--newer-than", str(self.start))
        self.assertIn("All passed. 1 tests executed.", result.stdout)

    def test_without_the_option_every_report_counts_as_before(self):
        old = self.reports / "TEST-com.example.FooTest.xml"
        old.write_text(REPORT)
        past = time.time() - 3600
        os.utime(old, (past, past))
        self.assertIn("All passed. 1 tests executed.", summarize(self.reports).stdout)


def report(*cases):
    """A report with the given (name, failed) cases of com.example.FooTest."""
    body = "".join(
        f'<testcase classname="com.example.FooTest" name="{name}">' + ('<failure message="boom"/>' if failed else "") +
        "</testcase>" for name, failed in cases)
    return f"<testsuite>{body}</testsuite>"


class BaselineTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.reports = self.root / "results"
        self.reports.mkdir()
        self.baseline = self.root / "baseline.txt"
        self.baseline.write_text("# comment\ncom.example.FooTest.known  # obsoleta: motivo\ncom.example.FooTest.fixed\n")

    def tearDown(self):
        self.directory.cleanup()

    def run_with(self, *cases):
        (self.reports / "TEST-com.example.FooTest.xml").write_text(report(*cases))
        return subprocess.run([sys.executable, "-I", str(SCRIPT), "--baseline", str(self.baseline), "--fail-on-new",
                               "T", "failure", "/dev/null", str(self.reports)], capture_output=True, text=True)

    def test_a_known_failure_does_not_fail(self):
        result = self.run_with(("known", True), ("other", False))
        self.assertEqual(0, result.returncode, result.stdout)
        self.assertIn("0 new failures, 1 known failures", result.stdout)

    def test_a_new_failure_fails_and_is_named(self):
        result = self.run_with(("known", True), ("broken", False), ("fresh", True))
        self.assertEqual(1, result.returncode)
        self.assertIn("NEW `com.example.FooTest.fresh`", result.stdout)

    def test_a_baseline_entry_that_passes_is_reported_as_fixed(self):
        result = self.run_with(("known", True), ("fixed", False))
        self.assertEqual(0, result.returncode)
        self.assertIn("take them out of the baseline", result.stdout)
        self.assertIn("`com.example.FooTest.fixed`", result.stdout)

    def test_an_entry_that_did_not_run_is_not_called_fixed(self):
        result = self.run_with(("known", True))
        self.assertIn("0 fixed", result.stdout)


if __name__ == "__main__":
    unittest.main()
