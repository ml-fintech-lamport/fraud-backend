#!/usr/bin/env python3
"""Fails the build when line coverage is below the thresholds, using every module's jacoco.xml.

Usage: python3 .github/scripts/coverage_gate.py   (from the repository root, after ./mvnw verify)
  core   = packages with a "domain" or "application" segment, all modules together: >= 80 %
  global = every line of every module: >= 75 %
A module without a report, or no core line at all, is a failure rather than a silent pass.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path, PurePosixPath

CORE_MINIMUM = 80.0
GLOBAL_MINIMUM = 75.0
REPORT = "target/site/jacoco/jacoco.xml"


def main():
    modules = re.findall(r"<module>(.+?)</module>", Path("pom.xml").read_text(encoding="utf-8"))
    # Report paths come from the file system; pom.xml only selects among them by name.
    reports = {path.parents[3].as_posix(): path for path in Path().glob("**/" + REPORT)}
    core, total, problems = [0, 0], [0, 0], []
    for module in modules:
        report = reports.get(PurePosixPath(module).as_posix())
        if report is None or not report.is_file():
            problems.append("no coverage report for " + module)
            continue
        counted = [0, 0]
        for package in ET.parse(report).getroot().findall("package"):
            for counter in package.findall("counter[@type='LINE']"):
                covered, missed = int(counter.get("covered")), int(counter.get("missed"))
                counted = [counted[0] + covered, counted[1] + covered + missed]
                if {"domain", "application"} & set(package.get("name").split("/")):
                    core = [core[0] + covered, core[1] + covered + missed]
        total = [total[0] + counted[0], total[1] + counted[1]]
        print("%-45s %s" % (module, describe(counted)))

    for label, value, minimum in (("domain+application", core, CORE_MINIMUM), ("global", total, GLOBAL_MINIMUM)):
        print("%-45s %s, minimum %.0f %%" % (label, describe(value), minimum))
        if not value[1] or 100.0 * value[0] / value[1] < minimum:
            problems.append("%s coverage below %.0f %%" % (label, minimum))

    for problem in problems:
        print("FAIL  " + problem)
    sys.exit(1 if problems else 0)


def describe(value):
    covered, lines = value
    return "%5.1f %% (%d/%d)" % (100.0 * covered / lines, covered, lines) if lines else "no line"


if __name__ == "__main__":
    main()
