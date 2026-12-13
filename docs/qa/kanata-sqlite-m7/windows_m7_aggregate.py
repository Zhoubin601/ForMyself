#!/usr/bin/env python3
"""Strict raw-frame verifier and recomputation aggregator for Kanata M7 Windows Android evidence."""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import math
import pathlib
import re
import statistics
import sys
from collections import defaultdict
from typing import Any

FRAME_RE = re.compile(r"(?:^|\s)M7_FULL_V1=([A-Za-z0-9:_-]+)\|(\d+)\|(\d+)\|(\d+)\|([0-9a-f]{64})\|([0-9a-f]+)\s*$")
LIMIT_512_MIB_KIB = 512 * 1024  # 524,288 KiB

TIER_SCALES = (1000, 10000, 100000)
VALID_ROUNDS = (1, 2, 3, 4, 5)
REPO_THRESHOLD_MS = {1000: 5000.0, 10000: 10000.0, 100000: 30000.0}
PAGING_THRESHOLD_MS = 1000.0
SEARCH_THRESHOLD_MS = 2000.0
HUNDRED_K_OP_THRESHOLD_MS = 120000.0

REQUIRED_MODES_PER_TIER = (
    "group1_seed",
    "group1_cold_and_reads",
    "group2_writes",
    "group2_migrator",
    "group2_two_worlds",
    "group3_backup",
    "group3_restore",
    "group3_rotation",
)


def nearest_rank_p95(values: list[float]) -> float:
    if not values:
        raise ValueError("Empty sample list")
    ordered = sorted(values)
    idx = math.ceil(0.95 * len(ordered)) - 1
    idx = max(0, min(idx, len(ordered) - 1))
    return float(ordered[idx])


def summarize_samples(values: list[float], threshold: float | None = None, unit: str = "ms") -> dict[str, Any]:
    if not values:
        return {
            "count": 0,
            "unit": unit,
            "raw": [],
            "min": None,
            "p50": None,
            "p95": None,
            "max": None,
            "mean": None,
            "threshold": threshold,
            "passed": False,
        }
    ordered = sorted(float(v) for v in values)
    p50_val = float(statistics.median(ordered))
    p95_val = nearest_rank_p95(ordered)
    max_val = float(ordered[-1])
    min_val = float(ordered[0])
    mean_val = float(statistics.fmean(ordered))
    passed = True if threshold is None else (max_val <= float(threshold))
    return {
        "count": len(values),
        "unit": unit,
        "raw": [round(float(v), 3) for v in values],
        "min": round(min_val, 3),
        "p50": round(p50_val, 3),
        "p95": round(p95_val, 3),
        "max": round(max_val, 3),
        "mean": round(mean_val, 3),
        "threshold": threshold,
        "passed": passed,
    }


def parse_frames_from_lines(lines: list[str], source_label: str = "<lines>") -> dict[str, dict[str, Any]]:
    buckets: dict[str, dict[str, Any]] = {}
    for line_no, raw in enumerate(lines, start=1):
        match = FRAME_RE.search(raw.rstrip("\r\n"))
        if not match:
            continue
        token, idx_s, count_s, bytes_len_s, digest, hex_chunk = match.groups()
        idx = int(idx_s)
        count = int(count_s)
        bytes_len = int(bytes_len_s)
        if count <= 0 or idx < 0 or idx >= count or bytes_len <= 0:
            raise ValueError(f"{source_label}:{line_no}: invalid chunk header for token={token}")
        entry = buckets.setdefault(
            token,
            {"count": count, "bytesLen": bytes_len, "sha256": digest, "chunks": {}},
        )
        if entry["count"] != count or entry["bytesLen"] != bytes_len or entry["sha256"] != digest:
            raise ValueError(f"{source_label}:{line_no}: inconsistent header for token={token}")
        prev = entry["chunks"].get(idx)
        if prev is not None:
            if prev != hex_chunk:
                raise ValueError(f"{source_label}:{line_no}: conflicting duplicate chunk {idx} for token={token}")
            continue
        entry["chunks"][idx] = hex_chunk

    decoded: dict[str, dict[str, Any]] = {}
    for token, entry in buckets.items():
        missing = [i for i in range(entry["count"]) if i not in entry["chunks"]]
        if missing:
            raise ValueError(f"{source_label}: incomplete frame token={token}, missing chunks={missing}")
        raw_hex = "".join(entry["chunks"][i] for i in range(entry["count"]))
        raw_bytes = bytes.fromhex(raw_hex)
        if len(raw_bytes) != entry["bytesLen"]:
            raise ValueError(
                f"{source_label}: byte length mismatch token={token}: {len(raw_bytes)} != {entry['bytesLen']}"
            )
        actual_sha = hashlib.sha256(raw_bytes).hexdigest()
        if actual_sha != entry["sha256"]:
            raise ValueError(f"{source_label}: sha256 mismatch token={token}: {actual_sha} != {entry['sha256']}")
        payload = json.loads(raw_bytes.decode("utf-8"))
        if payload.get("runToken") != token:
            raise ValueError(f"{source_label}: payload runToken mismatch for token={token}")
        decoded[token] = payload
    return decoded


def parse_frames_from_file(path: pathlib.Path) -> dict[str, dict[str, Any]]:
    text = path.read_text(encoding="utf-8", errors="replace")
    return parse_frames_from_lines(text.splitlines(), str(path))


def validate_profiler(profiler: dict[str, Any] | None, expect_renderer: bool, label: str) -> tuple[dict[str, Any], list[str]]:
    errors: list[str] = []
    if not isinstance(profiler, dict):
        return {}, [f"{label}: missing profiler payload"]

    main_procs = profiler.get("mainProcesses") or []
    renderer_procs = profiler.get("rendererProcesses") or []
    if not main_procs:
        errors.append(f"{label}: missing mainProcesses telemetry")
    if profiler.get("anySinglePidOver512MiB") is True:
        errors.append(f"{label}: profiler flagged anySinglePidOver512MiB=true")

    main_peaks: list[float] = []
    for p in main_procs:
        peak = p.get("effectivePeakKiB")
        if peak is None or peak <= 0:
            errors.append(f"{label}: main pid={p.get('pid')} invalid effectivePeakKiB={peak}")
        else:
            main_peaks.append(float(peak))
            if peak > LIMIT_512_MIB_KIB:
                errors.append(f"{label}: main pid={p.get('pid')} peak {peak} KiB > {LIMIT_512_MIB_KIB} KiB")

    renderer_peaks: list[float] = []
    for r in renderer_procs:
        peak = r.get("effectivePeakKiB")
        if peak is None or peak <= 0:
            errors.append(f"{label}: renderer pid={r.get('pid')} invalid effectivePeakKiB={peak}")
        else:
            renderer_peaks.append(float(peak))
            if peak > LIMIT_512_MIB_KIB:
                errors.append(f"{label}: renderer pid={r.get('pid')} peak {peak} KiB > {LIMIT_512_MIB_KIB} KiB")

    gap = bool(profiler.get("rendererLifecycleGap", False))
    if expect_renderer:
        if len(renderer_procs) < 1:
            errors.append(f"{label}: expected WebView renderer process but rendererProcesses empty")
        if gap:
            errors.append(f"{label}: rendererLifecycleGap={profiler.get('rendererMissingReason')}")

    if int(profiler.get("dbSizeMissingSamples") or 0) > 0:
        errors.append(f"{label}: dbSizeMissingSamples={profiler.get('dbSizeMissingSamples')} ({profiler.get('dbSizeMissingReason')})")

    extracted = {
        "mainPeakKiB": max(main_peaks) if main_peaks else None,
        "mainPeakMiB": round(max(main_peaks) / 1024.0, 2) if main_peaks else None,
        "rendererSinglePidPeakKiB": max(renderer_peaks) if renderer_peaks else None,
        "rendererSinglePidPeakMiB": round(max(renderer_peaks) / 1024.0, 2) if renderer_peaks else None,
        "rendererPidCount": len(renderer_procs),
        "rendererSwitched": bool(profiler.get("rendererSwitched", False)),
        "anyRendererExited": bool(profiler.get("anyRendererExited", False)),
        "upperBoundSumKiB": profiler.get("upperBoundSumKiB"),
        "concurrentSumRssPeakKiB": profiler.get("concurrentSumRssPeakKiB"),
        "mainCpuDeltaMs": profiler.get("mainCpuDeltaMs"),
        "rendererCpuDeltaMsSum": profiler.get("rendererCpuDeltaMsSum"),
        "rendererCpuComplete": bool(profiler.get("rendererCpuComplete", False)),
        "dbStartBytes": profiler.get("dbStartBytes"),
        "dbEndBytes": profiler.get("dbEndBytes"),
        "dbPeakSampledBytes": profiler.get("dbPeakSampledBytes"),
        "walStartBytes": profiler.get("walStartBytes"),
        "walEndBytes": profiler.get("walEndBytes"),
        "walPeakSampledBytes": profiler.get("walPeakSampledBytes"),
        "gcDelta": profiler.get("gcDelta") or {},
    }
    return extracted, errors


def check_preflight_env(env_data: dict[str, Any] | None, launch_data: dict[str, Any] | None) -> list[str]:
    errors: list[str] = []
    if not isinstance(env_data, dict):
        return ["Missing environment-result.json"]
    if env_data.get("status") != "PASSED":
        errors.append(f"Environment check status={env_data.get('status')}")
    obs = env_data.get("observed") or {}
    if str(obs.get("sdk")) != "34" or str(obs.get("release")) != "14":
        errors.append(f"Unexpected OS sdk/release: {obs.get('sdk')}/{obs.get('release')}")
    if obs.get("abi") != "x86_64":
        errors.append(f"Unexpected ABI: {obs.get('abi')}")
    mem = obs.get("memtotal_kib")
    if not isinstance(mem, int) or not (1572864 <= mem <= 2097152):
        errors.append(f"Guest MemTotal out of 2048 MiB contract [1572864, 2097152]: {mem}")
    if obs.get("cpu_online") != "0-3" or obs.get("nproc") != 4:
        errors.append(f"CPU topology mismatch: online={obs.get('cpu_online')}, nproc={obs.get('nproc')}")
    if obs.get("third_party_packages"):
        errors.append(f"Unexpected 3P packages on isolated AVD: {obs.get('third_party_packages')}")
    if not isinstance(launch_data, dict) or launch_data.get("status") != "PASSED":
        errors.append("Missing or failed emulator-launch-postboot.json")
    else:
        l_obs = launch_data.get("observed") or {}
        if l_obs.get("hw_ram_size_mib") != 2048 or l_obs.get("hw_cpu_ncore") != 4:
            errors.append(f"AVD hardware-qemu.ini mismatch: {l_obs}")
    return errors


def aggregate_evidence(run_root: pathlib.Path) -> dict[str, Any]:
    errors: list[str] = []
    meta_dir = run_root / "meta"

    env_path = meta_dir / "environment-result.json"
    launch_path = meta_dir / "emulator-launch-postboot.json"
    apk_path = meta_dir / "apk-hashes.json"
    ledger_path = meta_dir / "run-ledger.json"
    reg_path = meta_dir / "regressions-summary.json"

    env_data = json.loads(env_path.read_text(encoding="utf-8")) if env_path.is_file() else None
    launch_data = json.loads(launch_path.read_text(encoding="utf-8")) if launch_path.is_file() else None
    errors.extend(check_preflight_env(env_data, launch_data))

    if not apk_path.is_file():
        errors.append("Missing meta/apk-hashes.json")
        apk_info = {}
    else:
        apk_info = json.loads(apk_path.read_text(encoding="utf-8"))

    expected_tested_sha = apk_info.get("testedCodeSha")
    expected_app_apk_sha = apk_info.get("appApkSha256")
    expected_test_apk_sha = apk_info.get("testApkSha256")
    if not expected_tested_sha or not expected_app_apk_sha or not expected_test_apk_sha:
        errors.append("Incomplete testedCodeSha/appApkSha256/testApkSha256 in meta/apk-hashes.json")

    if not ledger_path.is_file():
        errors.append("Missing meta/run-ledger.json")
        ledger_entries = []
    else:
        ledger_entries = json.loads(ledger_path.read_text(encoding="utf-8"))

    # Parse all full-round raw logs directly from disk
    valid_records: dict[tuple[str, int, int], dict[str, Any]] = {}
    smoke_records: list[dict[str, Any]] = []
    seen_app_apks: set[str] = set()
    seen_test_apks: set[str] = set()

    for entry in ledger_entries:
        phase = entry.get("phase")
        log_rel = entry.get("logPath")
        token = entry.get("token")
        mode = entry.get("expectedMode")
        scale = entry.get("scale")
        rnd = entry.get("round")
        label = f"{phase}/{mode}/s={scale}/r={rnd}"
        if phase not in ("smoke", "full"):
            errors.append(f"{label}: nonformal phase in formal ledger")
            continue

        if entry.get("exitCode") != 0 or not entry.get("instrumentationOk", False):
            if phase == "full":
                errors.append(f"{label}: run failed exitCode={entry.get('exitCode')} instrOk={entry.get('instrumentationOk')}")
            continue
        log_file = run_root / log_rel if log_rel else None
        if not log_file or not log_file.is_file():
            errors.append(f"{label}: missing raw log file {log_rel}")
            continue
        try:
            frames = parse_frames_from_file(log_file)
        except Exception as exc:
            errors.append(f"{label}: raw frame parse failed: {exc}")
            continue
        if token not in frames:
            errors.append(f"{label}: missing expected frame token={token}")
            continue
        payload = frames[token]
        if payload.get("mode") != mode or payload.get("scale") != scale or payload.get("round") != rnd:
            errors.append(f"{label}: payload identity mismatch ({payload.get('mode')}, {payload.get('scale')}, {payload.get('round')})")
            continue
        seen_app_apks.add(payload.get("appApkSha256", ""))
        seen_test_apks.add(payload.get("testApkSha256", ""))
        if expected_app_apk_sha and payload.get("appApkSha256") != expected_app_apk_sha:
            errors.append(f"{label}: appApkSha256 mismatch")
        if expected_test_apk_sha and payload.get("testApkSha256") != expected_test_apk_sha:
            errors.append(f"{label}: testApkSha256 mismatch")

        if phase == "smoke" or rnd == 0 or payload.get("smoke") is True:
            if phase == "full":
                errors.append(f"{label}: smoke frame injected into full phase")
            smoke_records.append(payload)
            continue

        key = (mode, int(scale), int(rnd))
        if key in valid_records:
            errors.append(f"{label}: duplicate valid round entry")
            continue
        valid_records[key] = {"payload": payload, "ledger": entry}

    if len(seen_app_apks) > 1 or len(seen_test_apks) > 1:
        errors.append(f"Multiple candidate APKs detected across runs: app={seen_app_apks}, test={seen_test_apks}")

    # Verify completeness of 1k/10k/100k x rounds 1..5
    for scale in TIER_SCALES:
        for rnd in VALID_ROUNDS:
            for mode in REQUIRED_MODES_PER_TIER:
                if (mode, scale, rnd) not in valid_records:
                    errors.append(f"Missing valid run: mode={mode}, scale={scale}, round={rnd}")

    # Extract per-tier metrics & check invariants + Group 4 profiler limits
    tier_metrics: dict[int, dict[str, list[float]]] = {s: defaultdict(list) for s in TIER_SCALES}
    tier_profiler_rows: dict[int, dict[str, list[dict[str, Any]]]] = {s: defaultdict(list) for s in TIER_SCALES}
    cold_vs_seed_pid_checks: list[dict[str, Any]] = []
    invariant_failures: list[str] = []

    for scale in TIER_SCALES:
        for rnd in VALID_ROUNDS:
            seed_rec = valid_records.get(("group1_seed", scale, rnd))
            cold_rec = valid_records.get(("group1_cold_and_reads", scale, rnd))
            if seed_rec and cold_rec:
                seed_p = seed_rec["payload"]
                cold_p = cold_rec["payload"]
                cold_cs = cold_p["coldStart"]
                warm_rs = cold_p["warmResume"]
                seed_pid = seed_p.get("pid")
                cold_pid = cold_cs.get("coldPid")
                warm_pid = warm_rs.get("warmPid")
                host_force_ok = bool(cold_rec["ledger"].get("hostForceStoppedClean", False))
                same_warm = bool(warm_rs.get("samePidAsCold") and warm_pid == cold_pid)
                distinct_cold = bool(seed_pid and cold_pid and seed_pid != cold_pid and host_force_ok)
                if not distinct_cold:
                    invariant_failures.append(
                        f"s={scale}/r={rnd} group1 cold start PID not distinct or force-stop unverified: seedPid={seed_pid}, coldPid={cold_pid}, hostForceStoppedClean={host_force_ok}"
                    )
                if not same_warm:
                    invariant_failures.append(
                        f"s={scale}/r={rnd} group1 warm resume PID changed: coldPid={cold_pid}, warmPid={warm_pid}"
                    )
                cold_vs_seed_pid_checks.append({
                    "scale": scale, "round": rnd, "seedPid": seed_pid, "coldPid": cold_pid,
                    "warmPid": warm_pid, "hostForceStoppedClean": host_force_ok, "passed": distinct_cold and same_warm,
                })

                tier_metrics[scale]["coldStart_totalWallToReadableMs"].append(float(cold_cs["totalWallToReadableMs"]))
                tier_metrics[scale]["coldStart_unlockAndFirstReadMs"].append(float(cold_cs["unlockAndFirstReadMs"]))
                tier_metrics[scale]["warmResume_totalWallToReadableMs"].append(float(warm_rs["totalWallToReadableMs"]))

                dr = cold_p["diskReads"]
                tier_metrics[scale]["recent50Reopen_ms"].append(float(dr["recent50Reopen"]["ms"]))
                tier_metrics[scale]["recent50Warm_ms"].append(float(dr["recent50Warm"]["ms"]))
                tier_metrics[scale]["older50Reopen_ms"].append(float(dr["older50Reopen"]["ms"]))
                tier_metrics[scale]["older50Warm_ms"].append(float(dr["older50Warm"]["ms"]))
                tier_metrics[scale]["locate50Reopen_ms"].append(float(dr["locate50Reopen"]["ms"]))
                tier_metrics[scale]["locate50Warm_ms"].append(float(dr["locate50Warm"]["ms"]))
                tier_metrics[scale]["scopeCountAndIsolation_ms"].append(float(dr["scopeCountAndIsolation"]["ms"]))
                tier_metrics[scale]["memorySourceLookup_ms"].append(float(dr["memorySourceLookup"]["ms"]))
                tier_metrics[scale]["indexedSearchRecent_ms"].append(float(dr["indexedSearchRecent"]["ms"]))
                tier_metrics[scale]["indexedSearchDeep_ms"].append(float(dr["indexedSearchDeep"]["ms"]))

                prof, p_errs = validate_profiler(cold_p.get("profiler"), True, f"group1_cold_and_reads/s={scale}/r={rnd}")
                errors.extend(p_errs)
                if prof:
                    tier_profiler_rows[scale]["group1_cold_and_reads"].append(prof)

            writes_rec = valid_records.get(("group2_writes", scale, rnd))
            if writes_rec:
                wp = writes_rec["payload"]
                tier_metrics[scale]["singleInsertRepo_ms"].append(float(wp["singleInsertRepo"]["totalMs"]))
                tier_metrics[scale]["singleInsertReopenReadback_ms"].append(float(wp["singleInsertRepo"]["reopenReadbackMs"]))
                tier_metrics[scale]["streamSegmentedRepo_ms"].append(float(wp["streamSegmentedRepo"]["totalMs"]))
                tier_metrics[scale]["groupMultiSpeakerRepo_ms"].append(float(wp["groupMultiSpeakerRepo"]["totalMs"]))
                tier_metrics[scale]["batch128RepositoryCommit_ms"].append(float(wp["batch128RepositoryCommit"]["totalMs"]))
                ed = wp["editDeleteDependentsRepo"]
                tier_metrics[scale]["editDependents_ms"].append(float(ed["editMs"]))
                tier_metrics[scale]["deleteDependents_ms"].append(float(ed["deleteMs"]))
                for ev in wp["ordinaryEventsRepo"]["events"]:
                    tier_metrics[scale][f"ordinaryEvent_{ev['kind']}_ms"].append(float(ev["totalMs"]))
                prof, p_errs = validate_profiler(wp.get("profiler"), True, f"group2_writes/s={scale}/r={rnd}")
                errors.extend(p_errs)
                if prof:
                    tier_profiler_rows[scale]["group2_writes"].append(prof)

            mig_rec = valid_records.get(("group2_migrator", scale, rnd))
            if mig_rec:
                mp = mig_rec["payload"]
                tier_metrics[scale]["batchImportMigratorRepo_ms"].append(float(mp["migrator"]["totalMs"]))
                tier_metrics[scale]["batchImportMigratorReopen_ms"].append(float(mp["migrator"]["reopenReadbackMs"]))
                prof, p_errs = validate_profiler(mp.get("profiler"), True, f"group2_migrator/s={scale}/r={rnd}")
                errors.extend(p_errs)
                if prof:
                    tier_profiler_rows[scale]["group2_migrator"].append(prof)

            two_rec = valid_records.get(("group2_two_worlds", scale, rnd))
            if two_rec:
                tp = two_rec["payload"]
                if not tp["isolation"].get("isolationVerified"):
                    invariant_failures.append(f"s={scale}/r={rnd} twoPopulatedWorlds isolationVerified=false")
                tier_metrics[scale]["twoPopulatedWorldsIsolation_ms"].append(float(tp["isolation"]["totalMs"]))
                prof, p_errs = validate_profiler(tp.get("profiler"), True, f"group2_two_worlds/s={scale}/r={rnd}")
                errors.extend(p_errs)
                if prof:
                    tier_profiler_rows[scale]["group2_two_worlds"].append(prof)

            bkp_rec = valid_records.get(("group3_backup", scale, rnd))
            if bkp_rec:
                bp = bkp_rec["payload"]
                if bp.get("expectedProjectedSha256") != bp.get("actualProjectedSha256"):
                    invariant_failures.append(f"s={scale}/r={rnd} backup projectedSha mismatch")
                tier_metrics[scale]["fullBackup_totalMs"].append(float(bp["backup"]["totalMs"]))
                tier_metrics[scale]["fullBackup_wallWithVerifyMs"].append(float(bp["wallBackupMs"]) + float(bp["verifyReadbackMs"]))
                prof, p_errs = validate_profiler(bp.get("profiler"), True, f"group3_backup/s={scale}/r={rnd}")
                errors.extend(p_errs)
                if prof:
                    tier_profiler_rows[scale]["group3_backup"].append(prof)

            rst_rec = valid_records.get(("group3_restore", scale, rnd))
            if rst_rec:
                rp = rst_rec["payload"]
                if rp.get("expectedProjectedSha256") != rp.get("actualProjectedSha256"):
                    invariant_failures.append(f"s={scale}/r={rnd} restore projectedSha mismatch")
                tier_metrics[scale]["fullRestore_totalMs"].append(float(rp["restore"]["totalMs"]))
                tier_metrics[scale]["fullRestore_stagingMs"].append(float(rp["restore"]["stagingMs"]))
                tier_metrics[scale]["fullRestore_switchMs"].append(float(rp["restore"]["switchMs"]))
                prof, p_errs = validate_profiler(rp.get("profiler"), True, f"group3_restore/s={scale}/r={rnd}")
                errors.extend(p_errs)
                if prof:
                    tier_profiler_rows[scale]["group3_restore"].append(prof)

            rot_rec = valid_records.get(("group3_rotation", scale, rnd))
            if rot_rec:
                rtp = rot_rec["payload"]
                rot_obj = rtp["rotation"]
                if not (rot_obj.get("ok") and rtp.get("oldNativeRejected") and rtp.get("dekFingerprintUnchanged")
                        and rtp.get("logicalChecksumUnchanged") and rtp.get("dbShaUnchanged")):
                    invariant_failures.append(f"s={scale}/r={rnd} rotation integrity invariant failed")
                door_to_door = rtp.get("wallWithMountAndReadbackMs")
                if (type(door_to_door) not in (int, float) or not math.isfinite(door_to_door)
                        or door_to_door <= 0):
                    errors.append(f"s={scale}/r={rnd} invalid or missing rotation wallWithMountAndReadbackMs")
                else:
                    tier_metrics[scale]["fullRotation_totalMs"].append(float(door_to_door))
                tier_metrics[scale]["fullRotation_rotateOnlyMs"].append(float(rot_obj["rotateMs"]))
                prof, p_errs = validate_profiler(rtp.get("profiler"), True, f"group3_rotation/s={scale}/r={rnd}")
                errors.extend(p_errs)
                if prof:
                    tier_profiler_rows[scale]["group3_rotation"].append(prof)

    errors.extend(invariant_failures)

    # Compute Group 5 summaries + threshold gates
    metric_thresholds_by_scale: dict[int, dict[str, float]] = {}
    for s in TIER_SCALES:
        r_lim = REPO_THRESHOLD_MS[s]
        op_lim = HUNDRED_K_OP_THRESHOLD_MS if s == 100000 else None
        metric_thresholds_by_scale[s] = {
            "coldStart_totalWallToReadableMs": r_lim,
            "coldStart_unlockAndFirstReadMs": r_lim,
            "warmResume_totalWallToReadableMs": r_lim,
            "recent50Reopen_ms": r_lim,
            "recent50Warm_ms": PAGING_THRESHOLD_MS,
            "older50Reopen_ms": r_lim,
            "older50Warm_ms": PAGING_THRESHOLD_MS,
            "locate50Reopen_ms": r_lim,
            "locate50Warm_ms": PAGING_THRESHOLD_MS,
            "scopeCountAndIsolation_ms": PAGING_THRESHOLD_MS,
            "memorySourceLookup_ms": r_lim,
            "indexedSearchRecent_ms": SEARCH_THRESHOLD_MS,
            "indexedSearchDeep_ms": SEARCH_THRESHOLD_MS,
            "singleInsertRepo_ms": r_lim,
            "streamSegmentedRepo_ms": r_lim,
            "groupMultiSpeakerRepo_ms": r_lim,
            "batch128RepositoryCommit_ms": r_lim,
            "ordinaryEvent_move_ms": r_lim,
            "ordinaryEvent_support_ms": r_lim,
            "ordinaryEvent_rest_ms": r_lim,
            "ordinaryEvent_conflict_ms": r_lim,
            "ordinaryEvent_revoke_ms": r_lim,
            "editDependents_ms": r_lim,
            "deleteDependents_ms": r_lim,
            "twoPopulatedWorldsIsolation_ms": r_lim,
            "batchImportMigratorRepo_ms": HUNDRED_K_OP_THRESHOLD_MS if s == 100000 else r_lim,
            **({
                "fullBackup_totalMs": op_lim,
                "fullRestore_totalMs": op_lim,
                "fullRotation_totalMs": op_lim,
            } if op_lim is not None else {}),
        }

    metrics_summary: dict[str, dict[str, Any]] = {}
    threshold_failures: list[str] = []
    for s in TIER_SCALES:
        s_key = str(s)
        metrics_summary[s_key] = {}
        thresh_map = metric_thresholds_by_scale[s]
        for metric_name, vals in sorted(tier_metrics[s].items()):
            th = thresh_map.get(metric_name)
            stat = summarize_samples(vals, threshold=th, unit="ms")
            metrics_summary[s_key][metric_name] = stat
            if len(vals) != len(VALID_ROUNDS):
                threshold_failures.append(f"scale={s} {metric_name}: expected 5 samples, got {len(vals)}")
            if th is not None and not stat["passed"]:
                threshold_failures.append(f"scale={s} {metric_name}: max={stat['max']}ms > threshold={th}ms")

    # Group 4 per-PID Memory & Resource summary per tier & overall
    memory_summary: dict[str, Any] = {}
    overall_main_peak_kib = 0.0
    overall_renderer_peak_kib = 0.0
    for s in TIER_SCALES:
        s_key = str(s)
        memory_summary[s_key] = {}
        for scenario_mode, rows in sorted(tier_profiler_rows[s].items()):
            main_vals = [float(r["mainPeakKiB"]) for r in rows if r.get("mainPeakKiB") is not None]
            rend_vals = [float(r["rendererSinglePidPeakKiB"]) for r in rows if r.get("rendererSinglePidPeakKiB") is not None]
            if main_vals:
                overall_main_peak_kib = max(overall_main_peak_kib, max(main_vals))
            if rend_vals:
                overall_renderer_peak_kib = max(overall_renderer_peak_kib, max(rend_vals))
            memory_summary[s_key][scenario_mode] = {
                "mainPeakKiB": summarize_samples(main_vals, threshold=float(LIMIT_512_MIB_KIB), unit="KiB"),
                "rendererSinglePidPeakKiB": summarize_samples(rend_vals, threshold=float(LIMIT_512_MIB_KIB), unit="KiB"),
                "dbEndBytesMax": max((r["dbEndBytes"] for r in rows if r.get("dbEndBytes") is not None), default=None),
                "walPeakSampledBytesMax": max((r["walPeakSampledBytes"] for r in rows if r.get("walPeakSampledBytes") is not None), default=None),
                "rendererSwitchedCount": sum(1 for r in rows if r.get("rendererSwitched")),
                "rendererExitedCount": sum(1 for r in rows if r.get("anyRendererExited")),
            }

    # Regression suites gate
    regressions_ok = False
    regressions_summary: dict[str, Any] = {}
    if not reg_path.is_file():
        errors.append("Missing meta/regressions-summary.json")
    else:
        regressions_summary = json.loads(reg_path.read_text(encoding="utf-8"))
        regressions_ok = bool(regressions_summary.get("allPassed", False))
        if not regressions_ok:
            errors.append(f"Regression suite failures: {regressions_summary.get('failedChecks')}")

    all_errors = errors + threshold_failures
    verdict = "READY_FOR_INDEPENDENT_REVIEW" if not all_errors else "NO-GO"

    return {
        "schemaVersion": "windows-m7-full-v1",
        "verdict": verdict,
        "testedCodeSha": expected_tested_sha,
        "appApkSha256": expected_app_apk_sha,
        "testApkSha256": expected_test_apk_sha,
        "smokeExcludedCount": len(smoke_records),
        "validRoundCountPerScenario": len(VALID_ROUNDS),
        "overallMainMaxKiB": overall_main_peak_kib,
        "overallMainMaxMiB": round(overall_main_peak_kib / 1024.0, 2),
        "overallRendererSinglePidMaxKiB": overall_renderer_peak_kib,
        "overallRendererSinglePidMaxMiB": round(overall_renderer_peak_kib / 1024.0, 2),
        "perPidLimitKiB": LIMIT_512_MIB_KIB,
        "coldVsWarmPidChecks": cold_vs_seed_pid_checks,
        "metricsByScale": metrics_summary,
        "profilerByScaleAndScenario": memory_summary,
        "regressions": regressions_summary,
        "failures": all_errors,
    }


def render_markdown_tables(report: dict[str, Any]) -> str:
    lines = [
        f"# Kanata M7 Windows Android Full Evidence Aggregation",
        "",
        f"- Verdict: **{report['verdict']}**",
        f"- Tested Code SHA: `{report.get('testedCodeSha')}`",
        f"- App APK SHA-256: `{report.get('appApkSha256')}`",
        f"- Test APK SHA-256: `{report.get('testApkSha256')}`",
        f"- Smoke rounds parsed & excluded from valid counts: `{report['smokeExcludedCount']}`",
        f"- Overall Main Process Max Peak: `{report['overallMainMaxKiB']:.0f} KiB` (`{report['overallMainMaxMiB']:.2f} MiB` <= `512 MiB`)",
        f"- Overall Renderer Single-PID Max Peak: `{report['overallRendererSinglePidMaxKiB']:.0f} KiB` (`{report['overallRendererSinglePidMaxMiB']:.2f} MiB` <= `512 MiB`)",
        "",
    ]
    if report["failures"]:
        lines.append("## Failures / Gaps")
        for f in report["failures"]:
            lines.append(f"- {f}")
        lines.append("")

    for scale in TIER_SCALES:
        s_key = str(scale)
        lines.append(f"## Tier {scale} Metrics (ms, n=5, nearest-rank P95 = max)")
        lines.append("")
        lines.append("| Metric | Min | P50 | P95 (=Max) | Threshold | Pass | Raw 5 Rounds |")
        lines.append("| --- | ---: | ---: | ---: | ---: | :---: | --- |")
        for m_name, stat in report["metricsByScale"].get(s_key, {}).items():
            th_s = f"{stat['threshold']:.0f}" if stat["threshold"] is not None else "-"
            pass_s = "PASS" if stat["passed"] else "FAIL"
            raw_s = ", ".join(f"{x:.1f}" for x in stat["raw"])
            lines.append(
                f"| `{m_name}` | {stat['min']:.1f} | {stat['p50']:.1f} | {stat['p95']:.1f} | {th_s} | {pass_s} | [{raw_s}] |"
            )
        lines.append("")
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("run_root", type=pathlib.Path)
    parser.add_argument("--json-out", type=pathlib.Path, required=True)
    parser.add_argument("--md-out", type=pathlib.Path, required=True)
    args = parser.parse_args(argv)
    report = aggregate_evidence(args.run_root)
    args.json_out.parent.mkdir(parents=True, exist_ok=True)
    args.md_out.parent.mkdir(parents=True, exist_ok=True)
    args.json_out.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    args.md_out.write_text(render_markdown_tables(report), encoding="utf-8")
    print(f"verdict={report['verdict']} failures={len(report['failures'])}")
    return 0 if report["verdict"] == "READY_FOR_INDEPENDENT_REVIEW" else 1


if __name__ == "__main__":
    sys.exit(main())
