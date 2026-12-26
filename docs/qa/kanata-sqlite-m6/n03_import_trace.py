"""Fixed synthetic N-03 import diagnostics. No PID, TID, payload or secrets leave this parser."""
import argparse
import json
import re
from pathlib import Path

EXPECTED_PHASES = tuple((
    "IMPORT_BEGIN IMPORT_INPUT_OPENED IMPORT_INITIAL_INPUT_READ IMPORT_HEADER_ACCEPTED "
    "IMPORT_KDF_BEGIN IMPORT_KDF_Q1 IMPORT_KDF_Q2 IMPORT_KDF_Q3 IMPORT_KDF_Q4 IMPORT_KDF_RETURNED "
    "IMPORT_WRAP_KEY_BEGIN IMPORT_WRAP_KEY_RETURNED IMPORT_ENVELOPE_OPEN_BEGIN IMPORT_ENVELOPE_OPEN_RETURNED "
    "IMPORT_ENVELOPE_ACCEPTED IMPORT_MANIFEST_ACCEPTED IMPORT_ROWS_DB_OPEN_BEGIN IMPORT_ROWS_DB_OPEN_DONE "
    "IMPORT_ROWS_SCHEMA_READY IMPORT_STAGE_TRANSACTION_BEGAN IMPORT_STAGE_TRANSACTION_COMMITTED "
    "IMPORT_DONE TARGET_READBACK_BEGIN TARGET_READBACK_DONE"
).split())
TIMING_PHASES = {
    "IMPORT_KDF_BEGIN": 0,
    "IMPORT_KDF_Q1": 131072,
    "IMPORT_KDF_Q2": 262144,
    "IMPORT_KDF_Q3": 393216,
    "IMPORT_KDF_Q4": 524288,
    "IMPORT_KDF_RETURNED": 600000,
    "IMPORT_WRAP_KEY_BEGIN": 600000,
    "IMPORT_WRAP_KEY_RETURNED": 600000,
}
LINE = re.compile(r"^\d{2}-\d{2}\s+\S+\s+(\d+)\s+(\d+)\s+I\s+KanataM6N03\s*:\s*(N03_PHASE|N03_KDF_TIMING)=([A-Z0-9_,-]+)$")
METRIC = re.compile(r"^([A-Z0-9_]+),(\d{1,6}),(\d{1,8}),(-1|\d{1,8})$")
MAX_OBSERVED_MS = 86400000  # diagnostic sanity bound, not an acceptance timeout


def parse_trace(text):
    active, attempts = {}, []
    for line in text.splitlines():
        match = LINE.fullmatch(line)
        if not match:
            continue
        pid, tid, kind, value = match.groups()
        key = (pid, tid)
        if kind == "N03_PHASE" and value == EXPECTED_PHASES[0]:
            attempt = {"phases": [], "kdfTiming": [], "_bad": False}
            active[key] = attempt
            attempts.append(attempt)
        attempt = active.get(key)
        if attempt is None:
            continue
        if kind == "N03_PHASE":
            if value in EXPECTED_PHASES:
                attempt["phases"].append(value)
            continue
        metric = METRIC.fullmatch(value)
        if metric is None:
            attempt["_bad"] = True
            continue
        phase, iteration, wall, cpu = metric.groups()
        iteration, wall, cpu = int(iteration), int(wall), int(cpu)
        previous = attempt["kdfTiming"][-1] if attempt["kdfTiming"] else None
        if (phase not in TIMING_PHASES or TIMING_PHASES[phase] != iteration
                or not attempt["phases"] or attempt["phases"][-1] != phase
                or phase in {m["phase"] for m in attempt["kdfTiming"]}
                or wall > MAX_OBSERVED_MS or cpu > MAX_OBSERVED_MS
                or (previous is not None and wall < previous["elapsedMs"])
                or (previous is not None and cpu >= 0 and previous["threadCpuMs"] >= 0 and cpu < previous["threadCpuMs"])):
            attempt["_bad"] = True
            continue
        attempt["kdfTiming"].append({
            "phase": phase, "iterations": iteration, "elapsedMs": wall, "threadCpuMs": cpu,
        })
    result = []
    for attempt in attempts:
        phases, metrics = attempt["phases"], attempt["kdfTiming"]
        result.append({
            "phases": phases,
            "orderedReadbackObserved": tuple(phases) == EXPECTED_PHASES,
            "kdfTiming": metrics,
            "kdfTimingComplete": not attempt["_bad"] and tuple(m["phase"] for m in metrics) == tuple(TIMING_PHASES),
            "lastObservedPhase": phases[-1] if phases else None,
        })
    return result


def main():
    p = argparse.ArgumentParser()
    p.add_argument("log", type=Path)
    p.add_argument("report", type=Path)
    p.add_argument("--ordered-phases", type=Path)
    p.add_argument("--require-complete", action="store_true")
    args = p.parse_args()
    attempts = parse_trace(args.log.read_text(encoding="utf-8", errors="replace"))
    args.report.write_text(json.dumps({"diagnosticOnly": True, "traceVersion": 2, "attempts": attempts}, indent=2)+"\n", encoding="utf-8")
    if args.ordered_phases:
        args.ordered_phases.write_text("\n".join(" ".join(a["phases"]) for a in attempts)+"\n", encoding="utf-8")
    if args.require_complete and (len(attempts) != 1 or not attempts[0]["orderedReadbackObserved"] or not attempts[0]["kdfTimingComplete"]):
        raise SystemExit("N03_NO_COMPLETE_ORDERED_IMPORT_READBACK_AND_KDF_TRACE")


if __name__ == "__main__":
    main()
