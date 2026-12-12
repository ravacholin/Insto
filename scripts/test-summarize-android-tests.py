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
    return (f'<testsuite name="com.example.FooTest" tests="{len(cases)}" errors="0" skipped="0" '
            f'failures="{sum(failed for _, failed in cases)}">{body}</testsuite>')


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

    def run_with(self, *cases, outcome="failure", extra=""):
        log = self.root / "gradle.log"
        log.write_text(f"{len(cases)} tests completed, {sum(failed for _, failed in cases)} failed\n"
                       "> Task :app:testDebugUnitTest FAILED\n"
                       "Execution failed for task ':app:testDebugUnitTest'.\n"
                       "> There were failing tests. See the report at: file:///tmp/tests\n"
                       "BUILD FAILED in 1s\n" + extra)
        (self.reports / "TEST-com.example.FooTest.xml").write_text(report(*cases))
        return subprocess.run([sys.executable, "-I", str(SCRIPT), "--baseline", str(self.baseline), "--fail-on-new",
                               "T", outcome, str(log), str(self.reports)], capture_output=True, text=True)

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



    def test_known_failure_does_not_hide_another_failed_task_or_infrastructure(self):
        for extra in ("Could not resolve dependencies", "> Task :app:lintDebug FAILED",
                      "Gradle build daemon disappeared", "OutOfMemoryError"):
            with self.subTest(extra=extra):
                self.assertEqual(1, self.run_with(("known", True), extra=extra).returncode)

    def test_skipped_job_and_unexplained_failure_block(self):
        self.assertEqual(1, self.run_with(("known", True), outcome="skipped").returncode)
        self.assertEqual(1, self.run_with(("works", False)).returncode)

    def test_missing_empty_or_mixed_invalid_results_block_both_gates(self):
        xml = self.reports / "TEST-bad.xml"
        for flags in (("--require-results",), ("--baseline", str(self.baseline), "--fail-on-new")):
            with self.subTest(flags=flags):
                self.assertEqual(1, summarize(self.reports, *flags).returncode)
                good = self.reports / "TEST-com.example.FooTest.xml"
                good.write_text(report(("other", False)))
                for bad in ("<testsuite", "<other/>", "<testsuite/>", report(("other", False)),
                            report(("x", False)).replace('tests="1"', 'tests="2"'),
                            report(("x", False)).replace('name="x"', ''),
                            report(("x", False)).replace('</testcase>', '<skipped/></testcase>')):
                    xml.write_text(bad)
                    self.assertEqual(1, summarize(self.reports, *flags).returncode, bad)
                xml.unlink()
                good.unlink()

    def test_only_removals_or_comments_are_allowed_in_the_baseline(self):
        new = self.root / "new"
        command = [sys.executable, "-I", str(SCRIPT), "--check-baseline", str(self.baseline), str(new)]
        new.write_text("com.example.FooTest.known # updated\n")
        self.assertEqual(0, subprocess.run(command).returncode)
        new.write_text("com.example.FooTest.regression\n")
        self.assertEqual(1, subprocess.run(command, capture_output=True).returncode)

    def test_suite_checks_methods_sdk_variants_and_baseline_coverage(self):
        src = self.root / "app/src/test"
        (src / "java").mkdir(parents=True)
        (src / "test-tiers.txt").write_text("")
        (src / "java/FooTest.kt").write_text("""package com.example
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 36])
class FooTest {
  @Test fun known() {}
  @Test
  @Config(sdk = [36])
  fun fixed() {}
}
""")
        log = self.root / "log"
        log.write_text("> Task :app:testDebugUnitTest\nBUILD SUCCESSFUL in 1s\n")
        def run(*names):
            xml = self.reports / "TEST-com.example.FooTest.xml"
            xml.write_text(report(*[(name, False) for name in names]))
            return subprocess.run([sys.executable, "-I", str(SCRIPT), "--suite", "advisory",
                                   "--baseline", str(self.baseline), "--fail-on-new",
                                   "T", "success", str(log), str(self.reports)], cwd=self.root,
                                  capture_output=True, text=True)
        result = run("known", "fixed", "known[33]")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(1, run("known", "fixed").returncode)
        self.assertEqual(1, run("known", "fixed", "extra").returncode)
        self.assertEqual(1, run("known", "fixed", "known[33]", "fixed").returncode)
        self.baseline.write_text("com.example.FooTest.notRun\n")
        self.assertEqual(1, run("known", "fixed", "known[33]").returncode)


if __name__ == "__main__":
    unittest.main()
