#!/usr/bin/env python3
"""Summarize results without treating missing reports as passed tests.

With --baseline FILE the failures are split into new ones (not in the file), known ones and fixed ones (in the file
but passing now). --fail-on-new exits 1 only when a test that ran failed and is not in the baseline: the existing
failures stay visible without hiding a new regression. See docs/TESTING.md, «Baseline del nivel informativo».
"""
import argparse
import re
import xml.etree.ElementTree as ET
from pathlib import Path


def read_baseline(path):
    """`Class.method` per line; `#` starts a comment (the category and the reason). Blank lines are ignored."""
    known = set()
    for line in path.read_text(encoding="utf-8").splitlines():
        entry = line.split("#", 1)[0].strip()
        if entry:
            known.add(entry)
    return known


def compare(failures, passed, baseline):
    """New failures, known failures and baseline entries that passed in this run (only those that ran)."""
    failed = {name for name, _ in failures}
    new = [(name, message) for name, message in failures if name not in baseline]
    known = [(name, message) for name, message in failures if name in baseline]
    fixed = sorted(name for name in baseline if name in passed and name not in failed)
    return new, known, fixed


def summarize(outcome, log, reports, newer_than=None, baseline=None):
    failures = []
    passed = set()
    executed = 0
    unreadable = 0
    for report in sorted(reports.glob("TEST-*.xml")):
        # Reports older than this run (a task that did not run leaves the previous ones) are not this run's results.
        if newer_than is not None and report.stat().st_mtime < newer_than:
            continue
        try:
            cases = ET.parse(report).getroot().iter("testcase")
            for case in cases:
                if case.find("skipped") is not None:
                    continue
                executed += 1
                name = f"{case.get('classname')}.{case.get('name')}"
                problems = (*case.findall("failure"), *case.findall("error"))
                if not problems:
                    passed.add(name)
                for problem in problems:
                    message = " ".join((problem.get("message") or "").split())[:300]
                    failures.append((name, message))
        except (ET.ParseError, OSError):
            unreadable += 1

    failed_tasks = re.findall(r"^> Task (\S+) FAILED\b", log, flags=re.MULTILINE)
    infrastructure = re.search(
        r"Could not (resolve|download)|SDK location not found|No matching toolchains|"
        r"UnknownHostException|Failed to fetch maven artifact|Gradle build daemon disappeared|"
        r"toolchain installation .*capabilities|DaemonDisappearedException",
        log, re.IGNORECASE,
    )
    compilation = any(re.search(r":(?:compile|merge|process|package|assemble|dex|checkDebugAarMetadata)", task)
                      for task in failed_tasks)
    lint = any("lint" in task.lower() for task in failed_tasks)
    new = None
    if baseline is not None and executed:
        new, known, fixed = compare(failures, passed, baseline)
        print(f"Baseline: {len(new)} new failures, {len(known)} known failures, {len(fixed)} fixed.")
        for name, message in new:
            print(f"- NEW `{name}` — {message}")
        if fixed:
            print("Passing now (take them out of the baseline):")
            for name in fixed:
                print(f"- `{name}`")
        failures = known
    if outcome == "success" and executed and not failures and not unreadable and not new:
        print(f"All passed. {executed} tests executed.")
        return True, []
    if outcome == "skipped" or infrastructure:
        print("Infrastructure or setup failure. Check the job log and dependency or SDK setup.")
    elif compilation:
        print("Compilation or packaging failed.")
    elif not failures and not lint and outcome != "success":
        print("Gradle failed before it reported a test failure. Check the failed task and its log.")
    if lint:
        print("Android lint failed. See the lint report.")
    if not executed:
        print("No test results were produced.")
    else:
        label = "known failures" if new is not None else "failed assertions or errors"
        print(f"{executed} tests reported, {len(failures)} {label}.")
    if unreadable:
        print(f"{unreadable} test reports could not be read.")
    for name, message in failures:
        print(f"- `{name}` — {message}")
    return False, new or []


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--require-results", action="store_true")
    parser.add_argument("--newer-than", type=Path, help="only reports written after this file (the run's start)")
    parser.add_argument("--baseline", type=Path, help="known failures, one Class.method per line")
    parser.add_argument("--fail-on-new", action="store_true", help="exit 1 when a failure is not in the baseline")
    parser.add_argument("title")
    parser.add_argument("outcome")
    parser.add_argument("log", type=Path)
    parser.add_argument("reports", type=Path)
    args = parser.parse_args()
    print(f"## {args.title}")
    log = args.log.read_text(errors="replace") if args.log.is_file() else ""
    newer_than = args.newer_than.stat().st_mtime if args.newer_than else None
    baseline = read_baseline(args.baseline) if args.baseline else None
    passed, new = summarize(args.outcome, log, args.reports, newer_than, baseline)
    if args.require_results and args.outcome == "success" and not passed:
        raise SystemExit(1)
    if args.fail_on_new and new:
        raise SystemExit(1)
