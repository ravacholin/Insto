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


if __name__ == "__main__":
    unittest.main()
