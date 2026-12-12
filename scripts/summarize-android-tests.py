#!/usr/bin/env python3
"""Validate Gradle JUnit XML against the selected suite before applying the advisory baseline."""
import argparse
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # also under python -I
from android_test_inventory import SUITES, inventory

INFRASTRUCTURE = re.compile(
    r"Could not (resolve|download)|SDK location not found|No matching toolchains|"
    r"UnknownHostException|Failed to fetch maven artifact|Gradle build daemon disappeared|"
    r"toolchain installation .*capabilities|DaemonDisappearedException|OutOfMemoryError|"
    r"Could not (start|complete execution for) Gradle Test Executor|Process .* finished with non-zero exit",
    re.IGNORECASE,
)


def read_baseline(path):
    known = set()
    for line in path.read_text(encoding="utf-8").splitlines():
        entry = line.split("#", 1)[0].strip()
        if entry:
            if entry in known:
                raise ValueError(f"Duplicate baseline entry: {entry}")
            known.add(entry)
    return known


def read_report(path, strict):
    root = ET.parse(path).getroot()
    cases = root.findall("testcase")
    if root.tag != "testsuite" or not cases:
        raise ValueError("expected a non-empty testsuite")
    counts = dict(tests=len(cases), skipped=0, failures=0, errors=0)
    results = {}
    for case in cases:
        cls, method = case.get("classname", ""), case.get("name", "")
        if not cls.strip() or not method.strip() or root.get("name", cls) != cls:
            raise ValueError("invalid test class or method")
        name = f"{cls}.{method}"
        if name in results:
            raise ValueError(f"duplicate test {name}")
        if case.find("skipped") is not None:
            raise ValueError(f"skipped test {name}")
        problems = case.findall("failure") + case.findall("error")
        if len(problems) > 1 or any(c.tag not in ("failure", "error", "system-out", "system-err") for c in case):
            raise ValueError(f"invalid result for {name}")
        results[name] = None
        if problems:
            problem = problems[0]
            if problem.tag == "error" or INFRASTRUCTURE.search(ET.tostring(problem, encoding="unicode")):
                raise ValueError(f"test execution error in {name}")
            counts["failures"] += 1
            results[name] = " ".join(problem.get("message", "").split())[:300]
    if strict and not root.get("name"):
        raise ValueError("missing suite name")
    for key, actual in counts.items():
        if (strict or key in root.attrib) and root.get(key) != str(actual):
            raise ValueError(f"inconsistent {key} count (found {actual})")
    return results


def check_build(outcome, log, total, failed, advisory):
    """Only Gradle's one ordinary test-failure exit is explainable by the baseline."""
    if INFRASTRUCTURE.search(log):
        print("Infrastructure or setup failure. Check the job log and dependency or SDK setup.")
        return False
    tasks = re.findall(r"^> Task (\S+) FAILED\b", log, re.M)
    if outcome == "success" and not tasks and not failed and "BUILD FAILED" not in log:
        return True
    if (advisory and outcome == "failure" and failed and tasks == [":app:testDebugUnitTest"]
            and re.findall(r"^Execution failed for task '([^']+)'", log, re.M) == [":app:testDebugUnitTest"]
            and re.search(r"^> There were failing tests\.", log, re.M)
            and re.search(rf"^{total} tests completed, {failed} failed$", log, re.M)
            and re.search(r"^BUILD FAILED in ", log, re.M)):
        return True
    print(f"Unexpected Gradle outcome: {outcome}. Failed tasks: {', '.join(tasks) or 'unknown'}.")
    return False


def summarize(args):
    strict = args.require_results or args.fail_on_new or args.suite
    log = args.log.read_text(errors="replace") if args.log.is_file() else ""
    start = args.newer_than.stat().st_mtime_ns if args.newer_than else None
    baseline = read_baseline(args.baseline) if args.baseline else set()
    results = {}
    valid = True
    for path in sorted(args.reports.glob("TEST-*.xml")):
        try:
            if start is not None and path.stat().st_mtime_ns < start:
                if strict:
                    raise ValueError("stale report")
                continue
            cases = read_report(path, strict)
            if results.keys() & cases.keys():
                raise ValueError("duplicate tests across reports")
            results.update(cases)
        except (ET.ParseError, OSError, ValueError) as exc:
            print(f"Invalid report {path.name}: {exc}")
            valid = False
    if not results:
        print("No test results were produced.")
        return False
    if args.suite:
        expected = inventory()[args.suite]
        for label, names in (("Missing", expected - results.keys()), ("Unexpected", results.keys() - expected),
                             ("Baseline entries not run", baseline - results.keys())):
            if names:
                print(f"{label} ({len(names)}): " + ", ".join(sorted(names)[:20]))
                valid = False
        if not re.search(r"^> Task :app:testDebugUnitTest(?: FAILED)?$", log, re.M):
            print("Missing execution of :app:testDebugUnitTest in the current log.")
            valid = False
    failed = {name for name, error in results.items() if error is not None}
    new = failed - baseline
    if args.baseline:
        fixed = baseline.intersection(results) - failed
        print(f"Baseline: {len(new)} new failures, {len(failed & baseline)} known failures, {len(fixed)} fixed.")
        if fixed:
            print("Passing now (take them out of the baseline):")
            for name in sorted(fixed):
                print(f"- `{name}`")
    for name in sorted(failed):
        print(f"- {'NEW ' if name in new else ''}`{name}` — {results[name]}")
    build_ok = check_build(args.outcome, log, len(results), len(failed), args.fail_on_new)
    if valid and build_ok and not failed:
        print(f"All passed. {len(results)} tests executed.")
    else:
        print(f"{len(results)} tests reported, {len(failed)} failed.")
    return valid and build_ok and not new


if __name__ == "__main__":
    if sys.argv[1:2] == ["--check-baseline"]:
        before, after = map(Path, sys.argv[2:])
        added = read_baseline(after) - read_baseline(before)
        if added:
            sys.exit("New baseline entries are forbidden: " + ", ".join(sorted(added)))
        sys.exit(0)
    parser = argparse.ArgumentParser()
    parser.add_argument("--require-results", action="store_true")
    parser.add_argument("--suite", choices=SUITES)
    parser.add_argument("--newer-than", type=Path)
    parser.add_argument("--baseline", type=Path)
    parser.add_argument("--fail-on-new", action="store_true")
    parser.add_argument("title")
    parser.add_argument("outcome")
    parser.add_argument("log", type=Path)
    parser.add_argument("reports", type=Path)
    args = parser.parse_args()
    print(f"## {args.title}")
    try:
        passed = summarize(args)
    except (OSError, ValueError) as exc:
        sys.exit(str(exc))
    if (args.require_results or args.fail_on_new or args.suite) and not passed:
        sys.exit(1)
