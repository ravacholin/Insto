#!/usr/bin/env python3
"""Summarize results without treating missing reports as passed tests."""
import argparse
import re
import xml.etree.ElementTree as ET
from pathlib import Path


def summarize(outcome, log, reports, newer_than=None):
    failures = []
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
                for problem in (*case.findall("failure"), *case.findall("error")):
                    name = f"{case.get('classname')}.{case.get('name')}"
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
    if outcome == "success" and executed and not failures and not unreadable:
        print(f"All passed. {executed} tests executed.")
        return True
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
        print(f"{executed} tests reported, {len(failures)} failed assertions or errors.")
    if unreadable:
        print(f"{unreadable} test reports could not be read.")
    for name, message in failures:
        print(f"- `{name}` — {message}")
    return False


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--require-results", action="store_true")
    parser.add_argument("--newer-than", type=Path, help="only reports written after this file (the run's start)")
    parser.add_argument("title")
    parser.add_argument("outcome")
    parser.add_argument("log", type=Path)
    parser.add_argument("reports", type=Path)
    args = parser.parse_args()
    print(f"## {args.title}")
    log = args.log.read_text(errors="replace") if args.log.is_file() else ""
    newer_than = args.newer_than.stat().st_mtime if args.newer_than else None
    passed = summarize(args.outcome, log, args.reports, newer_than)
    if args.require_results and args.outcome == "success" and not passed:
        raise SystemExit(1)
