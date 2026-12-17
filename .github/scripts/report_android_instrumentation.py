#!/usr/bin/env python3
"""Publish Android-test diagnostics as GitHub check annotations.

The run and artifact log archives are not always available to the caller of the
workflow. These annotations make source-compilation diagnostics, JUnit counts,
test failures, and emulator cleanup status visible through the Checks API.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Iterable

MAX_ANNOTATION_CHARS = 5_000


def escape_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def escape_property(value: str) -> str:
    return (
        value.replace("%", "%25")
        .replace("\r", "%0D")
        .replace("\n", "%0A")
        .replace(":", "%3A")
        .replace(",", "%2C")
    )


def annotate(level: str, title: str, message: str) -> None:
    message = message.strip()
    if len(message) > MAX_ANNOTATION_CHARS:
        message = message[: MAX_ANNOTATION_CHARS - 20] + " … [truncated]"
    print(f"::{level} title={escape_property(title)}::{escape_data(message)}")


def read_lines(path_text: str | None) -> list[str]:
    if not path_text:
        return []
    try:
        return Path(path_text).read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError:
        return []


def failure_context(lines: Iterable[str], *, compilation: bool = False) -> str:
    materialized = [line.rstrip() for line in lines]
    if not materialized:
        return "No Gradle output log was available."

    if compilation:
        diagnostics = [
            line.strip()
            for line in materialized
            if re.search(r"\be:\s+file://", line)
            or re.search(r"\berror:\s+(?:unresolved reference|cannot find symbol|type mismatch)", line, re.I)
        ]
        if diagnostics:
            return "\n".join(diagnostics[-20:])

    markers = (
        "* What went wrong:",
        "FAILURE: Build failed with an exception.",
        "Execution failed for task",
        "Timed out waiting",
        "INSTRUMENTATION_FAILED",
        "No connected devices",
    )
    start = -1
    for index, line in enumerate(materialized):
        if any(marker in line for marker in markers):
            start = index
            break
    if start >= 0:
        context = [line.strip() for line in materialized[start : start + 35] if line.strip()]
        return "\n".join(context)

    tail = [line.strip() for line in materialized[-35:] if line.strip()]
    return "\n".join(tail) if tail else "Gradle failed without a textual diagnostic."


def report_compile(outcome: str, log_path: str | None) -> None:
    if outcome == "success":
        annotate("notice", "Android-test Kotlin compilation", "compileDebugAndroidTestKotlin completed successfully.")
    elif outcome == "failure":
        context = failure_context(read_lines(log_path), compilation=True)
        annotate(
            "error",
            "Android-test Kotlin compilation failed",
            f"compileDebugAndroidTestKotlin failed. Diagnostics:\n{context}",
        )
    else:
        annotate(
            "warning",
            "Android-test Kotlin compilation",
            f"compileDebugAndroidTestKotlin outcome: {outcome or 'unknown'}.",
        )


def local_name(tag: str) -> str:
    return tag.rsplit("}", 1)[-1]


def junit_reports(results_dir: Path) -> list[Path]:
    if not results_dir.is_dir():
        return []
    reports = sorted(path for path in results_dir.rglob("TEST-*.xml") if path.is_file())
    if reports:
        return reports
    # Some Android Gradle Plugin versions use a different prefix or emit only
    # an aggregate TESTS-TestSuites.xml report.
    return sorted(path for path in results_dir.rglob("*.xml") if path.is_file())


def case_result(case: ET.Element) -> tuple[str, str]:
    nodes = list(case.iter())[1:]
    failure_nodes = [node for node in nodes if local_name(node.tag) == "failure"]
    error_nodes = [node for node in nodes if local_name(node.tag) == "error"]
    skipped_nodes = [node for node in nodes if local_name(node.tag) == "skipped"]

    if failure_nodes:
        status, detail_nodes = "failed", failure_nodes
    elif error_nodes:
        status, detail_nodes = "error", error_nodes
    elif skipped_nodes:
        status, detail_nodes = "skipped", skipped_nodes
    else:
        return "passed", ""

    details: list[str] = []
    for node in detail_nodes:
        message = node.attrib.get("message", "").strip()
        text = (node.text or "").strip()
        if message:
            details.append(message)
        if text:
            details.append(text)
    return status, "\n".join(details)


def report_junit(results_dir_text: str) -> tuple[int, int, int, int, int, bool]:
    results_dir = Path(results_dir_text)
    reports = junit_reports(results_dir)
    if not reports:
        annotate(
            "warning",
            "Android instrumentation test results",
            f"No JUnit XML reports found under {results_dir_text}; runtime test counts cannot be confirmed from reports.",
        )
        return 0, 0, 0, 0, 0, False

    records: list[tuple[ET.Element, Path]] = []
    parse_errors: list[str] = []
    for report in reports:
        try:
            root = ET.parse(report).getroot()
        except (ET.ParseError, OSError) as error:
            parse_errors.append(f"{report}: {error}")
            continue
        for element in root.iter():
            if local_name(element.tag) == "testcase":
                records.append((element, report))

    if parse_errors:
        annotate("warning", "JUnit report parsing", "\n".join(parse_errors))

    if not records:
        annotate(
            "warning",
            "Android instrumentation test results",
            f"Found {len(reports)} JUnit XML file(s), but no testcase records; execution counts are unavailable.",
        )
        return 0, 0, 0, 0, 0, False

    outcomes: list[tuple[ET.Element, Path, str, str]] = []
    for case, report in records:
        status, detail = case_result(case)
        outcomes.append((case, report, status, detail))

    total = len(outcomes)
    failed = sum(status == "failed" for _, _, status, _ in outcomes)
    errors = sum(status == "error" for _, _, status, _ in outcomes)
    skipped = sum(status == "skipped" for _, _, status, _ in outcomes)
    passed = total - failed - errors - skipped
    executed = total - skipped
    summary = (
        f"JUnit testcase records: {total}; executed: {executed}; passed: {passed}; "
        f"failed: {failed}; errors: {errors}; skipped: {skipped}; reports: {len(reports)}."
    )
    level = "error" if failed or errors else "notice"
    annotate(level, "Android instrumentation test counts", summary)

    for case, report, status, detail in outcomes:
        if status not in {"failed", "error"}:
            continue
        class_name = case.attrib.get("classname", "unknown class")
        test_name = case.attrib.get("name", "unknown test")
        message = f"{class_name}.{test_name} ({status})"
        if detail:
            message += f"\n{detail}"
        message += f"\nReport: {report}"
        annotate("error", "Instrumented test failure", message)

    return total, passed, failed, errors, skipped, True


def emulator_processes() -> list[str]:
    proc_root = Path("/proc")
    if not proc_root.is_dir():
        return []
    found: list[str] = []
    own_pids = {os.getpid(), os.getppid()}
    for comm_file in proc_root.glob("[0-9]*/comm"):
        try:
            pid = int(comm_file.parent.name)
            if pid in own_pids:
                continue
            comm = comm_file.read_text(encoding="utf-8", errors="replace").strip()
            status_lines = (comm_file.parent / "status").read_text(encoding="utf-8", errors="replace").splitlines()
            state_line = next((line for line in status_lines if line.startswith("State:")), "")
            if state_line.split()[1:2] == ["Z"]:
                continue
            if comm.startswith("emulator") or comm.startswith("qemu-system"):
                found.append(f"pid {pid} ({comm})")
        except (OSError, ValueError, IndexError):
            continue
    return found


def adb_emulator_devices(adb: str) -> tuple[list[str], str]:
    try:
        result = subprocess.run([adb, "devices", "-l"], capture_output=True, text=True, timeout=20, check=False)
    except (OSError, subprocess.TimeoutExpired) as error:
        return [], str(error)
    if result.returncode != 0:
        return [], (result.stderr or result.stdout).strip() or f"adb exited {result.returncode}"
    devices = []
    for line in result.stdout.splitlines()[1:]:
        fields = line.split()
        if len(fields) >= 2 and fields[0].startswith("emulator-") and fields[1] == "device":
            devices.append(fields[0])
    return devices, ""


def report_emulator_cleanup(connected_outcome: str) -> str:
    if connected_outcome not in {"success", "failure"}:
        message = f"The emulator runner step outcome was {connected_outcome or 'unknown'}; no emulator run completed."
        annotate("notice", "Android emulator cleanup", message)
        return message

    adb = shutil.which("adb")
    deadline = time.monotonic() + 30
    while True:
        active_processes = emulator_processes()
        if adb:
            adb_devices, adb_error = adb_emulator_devices(adb)
        else:
            adb_devices, adb_error = [], "adb was not found on PATH"
        if not active_processes and not adb_devices:
            elapsed = time.monotonic() - (deadline - 30)
            if adb_error:
                message = (
                    f"No emulator/QEMU process remained after {elapsed:.0f}s, "
                    f"but ADB shutdown status could not be verified: {adb_error}."
                )
                annotate("warning", "Android emulator shutdown", message)
            else:
                message = (
                    f"No emulator/QEMU process or online emulator device remained after the runner step "
                    f"(confirmed after {elapsed:.0f}s)."
                )
                annotate("notice", "Android emulator shutdown", message)
            return message

        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        time.sleep(min(2, remaining))

    details = []
    if active_processes:
        details.append("emulator processes: " + ", ".join(active_processes))
    if adb_devices:
        details.append("online adb devices: " + ", ".join(adb_devices))
    message = "Emulator activity remained 30 seconds after the runner step: " + "; ".join(details)
    if adb_error:
        message += f"; adb status: {adb_error}"
    annotate("warning", "Android emulator shutdown", message)
    return message


def write_step_summary(lines: list[str]) -> None:
    path_text = os.environ.get("GITHUB_STEP_SUMMARY")
    if not path_text:
        return
    try:
        with Path(path_text).open("a", encoding="utf-8") as summary_file:
            summary_file.write("\n### Android instrumentation validation\n\n")
            summary_file.write("\n".join(f"- {line}" for line in lines) + "\n")
    except OSError as error:
        annotate("warning", "Android test summary", f"Could not write the job summary: {error}")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--compile-only", action="store_true")
    args = parser.parse_args()

    compile_outcome = os.environ.get("COMPILE_OUTCOME", "unknown")
    compile_log = os.environ.get("COMPILE_LOG")
    report_compile(compile_outcome, compile_log)
    summary_lines = [f"Android-test Kotlin compilation: **{compile_outcome}**."]

    if args.compile_only:
        write_step_summary(summary_lines)
        return 0

    connected_outcome = os.environ.get("CONNECTED_OUTCOME", "unknown")
    results_dir = os.environ.get("RESULTS_DIR", "app/build/outputs/androidTest-results/connected")
    total, passed, failed, errors, skipped, counts_available = report_junit(results_dir)
    if counts_available:
        summary_lines.append(
            f"Connected instrumentation tests: **{total} recorded, {passed} passed, "
            f"{failed} failed, {errors} errors, {skipped} skipped**."
        )
    else:
        summary_lines.append("Connected instrumentation test counts: **unavailable (no testcase records)**.")

    cleanup = report_emulator_cleanup(connected_outcome)
    summary_lines.append(f"Emulator cleanup: {cleanup}")

    if connected_outcome == "failure" and failed == 0 and errors == 0:
        log_path = os.environ.get("CONNECTED_LOG")
        context = failure_context(read_lines(log_path))
        annotate("error", "Connected Android-test diagnostics", context)

    write_step_summary(summary_lines)
    return 0


if __name__ == "__main__":
    sys.exit(main())
