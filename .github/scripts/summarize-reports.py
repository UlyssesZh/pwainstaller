#!/usr/bin/env python3
"""Write Gradle test and Android lint results to a GitHub Actions job summary."""

import argparse
import html
import os
from pathlib import Path
import xml.etree.ElementTree as ET


def read_report(path, problems):
	try:
		return ET.parse(path).getroot()
	except (OSError, ET.ParseError) as error:
		problems.append(f"Cannot read {path}: {error}")
		return None


def test_report(label, pattern, problems, failures, skipped):
	reports = sorted(Path.cwd().glob(pattern))
	if not reports:
		problems.append(f"No test reports were produced for {label}.")
		return f"| {label} | — | — | — | — | — |"

	totals = dict.fromkeys(("passed", "failures", "errors", "skipped", "tests"), 0)
	valid_reports = 0
	for path in reports:
		root = read_report(path, problems)
		if root is None:
			continue
		cases = list(root.iter("testcase"))
		counts = {
			"tests": len(cases),
			"failures": sum(case.find("failure") is not None for case in cases),
			"errors": sum(case.find("error") is not None for case in cases),
			"skipped": sum(case.find("skipped") is not None for case in cases),
		}
		try:
			counts = {key: int(root.get(key, value)) for key, value in counts.items()}
		except ValueError as error:
			problems.append(f"Invalid test counts in {path}: {error}")
			continue
		valid_reports += 1
		counts["passed"] = max(0, counts["tests"] - counts["failures"] - counts["errors"] - counts["skipped"])
		for key, value in counts.items():
			totals[key] += value
		for case in cases:
			name = f"{case.get('classname', label)}.{case.get('name', 'unnamed test')}"
			for result in case:
				if result.tag in ("failure", "error", "skipped"):
					message = result.get("message", "")
					trace = "".join(result.itertext()).strip()
					detail = f"{name}\n{message}\n{trace}".strip()
					if result.tag == "skipped":
						skipped.append(detail)
					else:
						failures.append(detail)
	if not valid_reports:
		return f"| {label} | — | — | — | — | — |"
	return f"| {label} | " + " | ".join(str(value) for value in totals.values()) + " |"


def lint_report(module, problems, failures):
	path = Path(f"{module}/build/reports/lint-results-debug.xml")
	if not path.exists():
		problems.append(f"No lint report was produced for {module}.")
		return f"| {module} | — | — | — |"
	root = read_report(path, problems)
	if root is None:
		return f"| {module} | — | — | — |"
	errors = warnings = other = 0
	for issue in root.findall("issue"):
		severity = issue.get("severity", "")
		if severity in ("Error", "Fatal"):
			errors += 1
			location = issue.find("location")
			source = ""
			if location is not None:
				source = f"{location.get('file', '')}:{location.get('line', '')}"
			failures.append(f"{module}: {issue.get('id', '')}\n{source}\n{issue.get('message', '')}")
		elif severity == "Warning":
			warnings += 1
		else:
			other += 1
	return f"| {module} | {errors} | {warnings} | {other} |"


def append_details(lines, title, entries):
	if not entries:
		return
	lines.extend(("", f"<details><summary>{title} ({len(entries)})</summary>", ""))
	for entry in entries[:50]:
		excerpt = entry[:4000]
		if len(entry) > len(excerpt):
			excerpt += "\n… (truncated; see full reports)"
		lines.extend((f"<pre>{html.escape(excerpt)}</pre>", ""))
	if len(entries) > 50:
		lines.append("Only the first 50 entries are shown; see the full reports for the rest.")
	lines.append("</details>")


def main():
	parser = argparse.ArgumentParser(description=__doc__)
	parser.add_argument("kind", choices=("checks", "device"))
	parser.add_argument("--api-level", default="")
	args = parser.parse_args()
	title = "JVM tests and lint" if args.kind == "checks" else f"Device tests (API {args.api_level})"
	lines = [f"## {html.escape(title)}", "", f"**Check step:** {html.escape(os.environ.get('REPORT_OUTCOME', 'unknown'))}", ""]
	problems, failures, skipped = [], [], []
	lines.extend(("| Tests | Passed | Failed | Errors | Skipped | Total |", "| --- | ---: | ---: | ---: | ---: | ---: |"))
	groups = (
		(("core", "core/build/test-results/test/TEST-*.xml"), ("app", "app/build/test-results/testDebugUnitTest/TEST-*.xml"))
		if args.kind == "checks"
		else ((f"API {args.api_level}", "app/build/outputs/androidTest-results/connected/debug/TEST-*.xml"),)
	)
	for label, pattern in groups:
		lines.append(test_report(label, pattern, problems, failures, skipped))
	if args.kind == "checks":
		lines.extend(("", "### Android lint", "", "| Module | Errors | Warnings | Other |", "| --- | ---: | ---: | ---: |"))
		for module in ("app", "browser"):
			lines.append(lint_report(module, problems, failures))
	append_details(lines, "Failures and lint errors", failures)
	append_details(lines, "Skipped tests", skipped)
	if problems:
		lines.extend(("", "### Report availability", ""))
		lines.extend(f"- {html.escape(problem)}" for problem in problems)
	artifact_url = os.environ.get("REPORT_URL")
	if artifact_url:
		lines.extend(("", f"[Download full reports]({artifact_url})"))
	with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as summary:
		summary.write("\n".join(lines) + "\n")


if __name__ == "__main__":
	main()
