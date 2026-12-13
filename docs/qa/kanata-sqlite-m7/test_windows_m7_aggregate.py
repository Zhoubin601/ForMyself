#!/usr/bin/env python3
import hashlib
import json
import pathlib
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import windows_m7_aggregate as agg
import run_windows_full_m7 as runner


def make_chunked_log(payload: dict) -> str:
    raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    digest = hashlib.sha256(raw).hexdigest()
    token = payload["runToken"]
    chunk = 512
    parts = [raw[i : i + chunk] for i in range(0, len(raw), chunk)]
    lines = []
    for i, part in enumerate(parts):
        lines.append(f"01-01 00:00:00.000  1000  1000 I KanataM7Full: M7_FULL_V1={token}|{i}|{len(parts)}|{len(raw)}|{digest}|{part.hex()}")
    return "\n".join(lines) + "\n"


def sample_profiler(main_kib: int = 120000, renderer_kibs: list[int] | None = None, gap: bool = False) -> dict:
    renderers = renderer_kibs if renderer_kibs is not None else [90000]
    return {
        "anySinglePidOver512MiB": any(k > agg.LIMIT_512_MIB_KIB for k in ([main_kib] + renderers)),
        "expectWebViewRenderer": True,
        "rendererLifecycleGap": gap,
        "rendererMissingReason": "NO_WEBVIEW_RENDERER_OBSERVED" if gap else None,
        "mainProcesses": [{"pid": 2001, "effectivePeakKiB": main_kib}],
        "rendererProcesses": [{"pid": 3000 + i, "effectivePeakKiB": k} for i, k in enumerate(renderers)],
        "upperBoundSumKiB": main_kib + sum(renderers),
        "concurrentSumRssPeakKiB": main_kib + (max(renderers) if renderers else 0),
        "mainCpuDeltaMs": 120.0,
        "rendererCpuDeltaMsSum": 250.0,
        "rendererCpuComplete": True,
        "rendererSwitched": len(renderers) > 1,
        "anyRendererExited": False,
        "dbStartBytes": 4096,
        "dbEndBytes": 65536,
        "dbPeakSampledBytes": 65536,
        "walStartBytes": 0,
        "walEndBytes": 0,
        "walPeakSampledBytes": 4096,
        "dbSizeMissingSamples": 0,
        "gcDelta": {"art.gc.gc-count": 1},
    }


def populate_valid_run_root(root: pathlib.Path, renderer_kibs_fn=None, fail_100k_search: bool = False,
                            rotation_wall=lambda _scale, rnd: 1600 + rnd) -> None:
    meta = root / "meta"
    logs = root / "logs"
    meta.mkdir(parents=True, exist_ok=True)
    logs.mkdir(parents=True, exist_ok=True)

    sha = "a" * 40
    app_sha = "b" * 64
    test_sha = "c" * 64
    (meta / "environment-result.json").write_text(json.dumps({
        "status": "PASSED",
        "observed": {"sdk": 34, "release": "14", "abi": "x86_64", "memtotal_kib": 2021096, "cpu_online": "0-3", "nproc": 4, "third_party_packages": []},
    }), encoding="utf-8")
    (meta / "emulator-launch-postboot.json").write_text(json.dumps({
        "status": "PASSED",
        "observed": {"hw_ram_size_mib": 2048, "hw_cpu_ncore": 4},
    }), encoding="utf-8")
    (meta / "apk-hashes.json").write_text(json.dumps({
        "testedCodeSha": sha, "appApkSha256": app_sha, "testApkSha256": test_sha,
    }), encoding="utf-8")
    (meta / "regressions-summary.json").write_text(json.dumps({"allPassed": True, "failedChecks": []}), encoding="utf-8")

    ledger = []

    def add_entry(phase: str, mode: str, scale: int, rnd: int, payload_extra: dict, extra_ledger: dict | None = None):
        token = f"{sha}:{mode}-{scale}-{rnd}:{rnd:032x}"
        payload = {
            "runToken": token,
            "mode": mode,
            "scale": scale,
            "round": rnd,
            "smoke": phase == "smoke",
            "pid": 500 + rnd if mode == "group1_seed" else 700 + rnd,
            "appApkSha256": app_sha,
            "testApkSha256": test_sha,
            **payload_extra,
        }
        rel = f"logs/{phase}_{mode}_{scale}_r{rnd}.log"
        (root / rel).write_text(make_chunked_log(payload), encoding="utf-8")
        entry = {
            "phase": phase, "expectedMode": mode, "scale": scale, "round": rnd,
            "token": token, "exitCode": 0, "instrumentationOk": True, "logPath": rel,
            **(extra_ledger or {}),
        }
        ledger.append(entry)

    # Smoke record (should be excluded from 5 valid rounds!)
    add_entry("smoke", "group1_seed", 1000, 0, {})

    for scale in agg.TIER_SCALES:
        for rnd in agg.VALID_ROUNDS:
            rk = renderer_kibs_fn(scale, rnd) if renderer_kibs_fn else [85000]
            prof = sample_profiler(110000, rk)
            add_entry("full", "group1_seed", scale, rnd, {})
            deep_search_ms = 2500.0 if (fail_100k_search and scale == 100000 and rnd == 5) else 250.0 + rnd
            add_entry("full", "group1_cold_and_reads", scale, rnd, {
                "coldStart": {"coldPid": 700 + rnd, "totalWallToReadableMs": 1200 + rnd * 10, "unlockAndFirstReadMs": 400 + rnd},
                "warmResume": {"warmPid": 700 + rnd, "samePidAsCold": True, "totalWallToReadableMs": 300 + rnd},
                "diskReads": {
                    "recent50Reopen": {"ms": 420 + rnd}, "recent50Warm": {"ms": 18 + rnd},
                    "older50Reopen": {"ms": 430 + rnd}, "older50Warm": {"ms": 20 + rnd},
                    "locate50Reopen": {"ms": 410 + rnd}, "locate50Warm": {"ms": 19 + rnd},
                    "scopeCountAndIsolation": {"ms": 5 + rnd},
                    "memorySourceLookup": {"ms": 8 + rnd},
                    "indexedSearchRecent": {"ms": 25 + rnd},
                    "indexedSearchDeep": {"ms": deep_search_ms},
                },
                "profiler": prof,
            }, {"hostForceStoppedClean": True})
            add_entry("full", "group2_writes", scale, rnd, {
                "singleInsertRepo": {"totalMs": 30 + rnd, "reopenReadbackMs": 200},
                "streamSegmentedRepo": {"totalMs": 120 + rnd},
                "groupMultiSpeakerRepo": {"totalMs": 160 + rnd},
                "batch128RepositoryCommit": {"totalMs": 95 + rnd},
                "ordinaryEventsRepo": {"events": [{"kind": k, "totalMs": 20 + rnd} for k in ("move", "support", "rest", "conflict", "revoke")]},
                "editDeleteDependentsRepo": {"editMs": 35 + rnd, "deleteMs": 28 + rnd},
                "profiler": prof,
            })
            add_entry("full", "group2_migrator", scale, rnd, {
                "migrator": {"totalMs": 500 + rnd, "reopenReadbackMs": 150},
                "profiler": prof,
            })
            add_entry("full", "group2_two_worlds", scale, rnd, {
                "isolation": {"isolationVerified": True, "totalMs": 300 + rnd},
                "profiler": prof,
            })
            add_entry("full", "group3_backup", scale, rnd, {
                "expectedProjectedSha256": "e" * 64, "actualProjectedSha256": "e" * 64,
                "wallBackupMs": 1000 + rnd, "verifyReadbackMs": 500,
                "backup": {"totalMs": 1000 + rnd}, "profiler": prof,
            })
            add_entry("full", "group3_restore", scale, rnd, {
                "expectedProjectedSha256": "e" * 64, "actualProjectedSha256": "e" * 64,
                "restore": {"totalMs": 1800 + rnd, "stagingMs": 1200, "switchMs": 600}, "profiler": prof,
            })
            add_entry("full", "group3_rotation", scale, rnd, {
                "oldNativeRejected": True, "dekFingerprintUnchanged": True,
                "logicalChecksumUnchanged": True, "dbShaUnchanged": True,
                "rotation": {"ok": True, "totalMs": 1500 + rnd, "rotateMs": 1000 + rnd},
                "wallWithMountAndReadbackMs": rotation_wall(scale, rnd),
                "profiler": prof,
            })

    (meta / "run-ledger.json").write_text(json.dumps(ledger), encoding="utf-8")


class WindowsM7AggregateTests(unittest.TestCase):
    def test_nearest_rank_p95_for_five_rounds_equals_max(self):
        s = agg.summarize_samples([10.0, 50.0, 20.0, 40.0, 30.0], threshold=60.0)
        self.assertEqual(s["p50"], 30.0)
        self.assertEqual(s["p95"], 50.0)
        self.assertEqual(s["max"], 50.0)
        self.assertTrue(s["passed"])

    def test_valid_full_matrix_passes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            populate_valid_run_root(root)
            rep = agg.aggregate_evidence(root)
            self.assertEqual(rep["verdict"], "READY_FOR_INDEPENDENT_REVIEW", rep["failures"])
            self.assertEqual(rep["smokeExcludedCount"], 1)
            self.assertEqual(rep["metricsByScale"]["1000"]["indexedSearchDeep_ms"]["count"], 5)

    def test_single_renderer_over_512mib_fails_even_if_avg_below(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            populate_valid_run_root(
                root,
                renderer_kibs_fn=lambda scale, rnd: [530000, 60000] if (scale == 100000 and rnd == 3) else [90000],
            )
            rep = agg.aggregate_evidence(root)
            self.assertEqual(rep["verdict"], "NO-GO")
            self.assertTrue(any("524288" in f or "anySinglePidOver512MiB" in f for f in rep["failures"]))

    def test_search_over_2s_at_100k_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            populate_valid_run_root(root, fail_100k_search=True)
            rep = agg.aggregate_evidence(root)
            self.assertEqual(rep["verdict"], "NO-GO")
            self.assertTrue(any("indexedSearchDeep_ms" in f for f in rep["failures"]))

    def test_door_to_door_rotation_above_cap_cannot_pass(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            populate_valid_run_root(root, rotation_wall=lambda scale, rnd: 120059
                                    if scale == 100000 and rnd == 1 else 2000)
            rep = agg.aggregate_evidence(root)
            self.assertEqual(rep["verdict"], "NO-GO")
            self.assertEqual(rep["metricsByScale"]["100000"]["fullRotation_totalMs"]["max"], 120059)

    def test_missing_door_to_door_rotation_is_not_substituted(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            populate_valid_run_root(root, rotation_wall=lambda scale, rnd: None
                                    if scale == 100000 and rnd == 1 else 2000)
            rep = agg.aggregate_evidence(root)
            self.assertEqual(rep["verdict"], "NO-GO")
            self.assertTrue(any("wallWithMountAndReadbackMs" in f for f in rep["failures"]))

    def test_corrupt_chunk_sha_rejected(self):
        log = make_chunked_log({"runToken": "tok1", "x": "hello world" * 100})
        tampered = log.replace("68656c6c6f", "4141414141", 1)
        with self.assertRaises(ValueError):
            agg.parse_frames_from_lines(tampered.splitlines(), "tampered")


class WindowsM7RunnerGatesTests(unittest.TestCase):
    def main_args(self, root, phase="full", extra=()):
        return patch.object(sys, "argv", ["runner", "--repo", str(root / "repo"),
                                         "--out", str(root / "out"), "--phase", phase, *extra])

    def cmd(self, dirty=False, npm_rc=0):
        def stub(args, **_kwargs):
            if args[0] == "npm.cmd":
                return subprocess.CompletedProcess(args, npm_rc, "npm log", "")
            stdout = "a" * 40 if args[:2] == ["git", "rev-parse"] else (" M changed.py" if dirty else "")
            return subprocess.CompletedProcess(args, 0, stdout, "")
        return stub

    def test_refuses_to_overwrite_existing_evidence(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            original = root / "out" / "original.log"
            original.parent.mkdir()
            original.write_text("old evidence")
            with self.main_args(root), patch.object(runner, "run_cmd") as command:
                self.assertEqual(runner.main(), 2)
                command.assert_not_called()
            self.assertEqual(original.read_text(), "old evidence")

    def test_dirty_full_candidate_never_contacts_device(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            with self.main_args(root), patch.object(runner, "run_cmd", side_effect=self.cmd(dirty=True)), \
                 patch.object(runner, "ensure_device_preflight") as preflight:
                self.assertEqual(runner.main(), 2)
                preflight.assert_not_called()
            self.assertFalse((root / "out").exists())

    def test_failed_npm_check_keeps_log_without_building(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            with self.main_args(root), patch.object(runner, "run_cmd", side_effect=self.cmd(npm_rc=1)), \
                 patch.object(runner, "ensure_device_preflight", return_value=(True, [])), \
                 patch.object(runner, "clean_transient_assets"), \
                 patch.object(runner, "gradle_build_and_install") as build:
                self.assertEqual(runner.main(), 1)
                build.assert_not_called()
            self.assertEqual((root / "out/meta/npm-check.log").read_text(), "npm log")

    def test_failed_smoke_keeps_ledger_without_starting_tiers(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            def smoke(_repo, _root, _sha, phase, scale, rnd, ledger):
                ledger.append({"phase": phase, "scale": scale, "round": rnd})
                return ["synthetic failure"]
            with self.main_args(root), patch.object(runner, "run_cmd", side_effect=self.cmd()), \
                 patch.object(runner, "ensure_device_preflight", return_value=(True, [])), \
                 patch.object(runner, "clean_transient_assets") as cleanup, \
                 patch.object(runner, "generate_transient_assets"), \
                 patch.object(runner, "gradle_build_and_install"), \
                 patch.object(runner, "run_m7_tier_round", side_effect=smoke) as run_round, \
                 patch.object(runner, "run_regressions") as regressions:
                self.assertEqual(runner.main(), 1)
                self.assertEqual(run_round.call_count, 1)
                self.assertEqual(cleanup.call_count, 2)
                regressions.assert_not_called()
            ledger = json.loads((root / "out/meta/run-ledger.json").read_text())
            self.assertEqual(ledger, [{"phase": "smoke", "scale": 1000, "round": 0}])


    def test_full_requires_three_qualifying_tiers_without_counting_them(self):
        for fail_qualification in (True, False):
            with self.subTest(fail_qualification=fail_qualification), tempfile.TemporaryDirectory() as tmp:
                root = pathlib.Path(tmp)
                calls = []

                def tier(_repo, _root, _sha, phase, scale, rnd, ledger):
                    calls.append((phase, scale, rnd))
                    ledger.extend({"phase": phase} for _ in range(8))
                    return ["blocked"] if (fail_qualification and phase == "qualify" and scale == 100000) else []

                with self.main_args(root), patch.object(runner, "run_cmd", side_effect=self.cmd()), \
                     patch.object(runner, "ensure_device_preflight", return_value=(True, [])), \
                     patch.object(runner, "clean_transient_assets"), \
                     patch.object(runner, "generate_transient_assets"), \
                     patch.object(runner, "gradle_build_and_install"), \
                     patch.object(runner, "run_m7_tier_round", side_effect=tier), \
                     patch.object(runner, "run_regressions") as regressions:
                    self.assertEqual(runner.main(), int(fail_qualification))
                    self.assertEqual(regressions.call_count, int(not fail_qualification))
                self.assertEqual(calls[:4], [("smoke", 1000, 0)] +
                                 [("qualify", scale, 1) for scale in runner.M7_SCALES])
                self.assertEqual(sum(phase == "full" for phase, _, _ in calls), 0 if fail_qualification else 15)
                meta = root / "out/meta"
                self.assertEqual(len(json.loads((meta / "qualification-ledger.json").read_text())), 24)
                formal = json.loads((meta / "run-ledger.json").read_text())
                self.assertEqual(len(formal), 8 if fail_qualification else 128)
                self.assertFalse(any(entry["phase"] == "qualify" for entry in formal))

    def test_failed_formal_tier_does_not_start_another_round(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            calls = []
            def tier(_repo, _root, _sha, phase, scale, rnd, ledger):
                calls.append((phase, scale, rnd))
                ledger.extend({"phase": phase} for _ in range(8))
                return ["blocked"] if phase == "full" else []
            with self.main_args(root), patch.object(runner, "run_cmd", side_effect=self.cmd()), \
                 patch.object(runner, "ensure_device_preflight", return_value=(True, [])), \
                 patch.object(runner, "clean_transient_assets"), \
                 patch.object(runner, "generate_transient_assets"), \
                 patch.object(runner, "gradle_build_and_install"), \
                 patch.object(runner, "run_m7_tier_round", side_effect=tier), \
                 patch.object(runner, "run_regressions") as regressions:
                self.assertEqual(runner.main(), 1)
                regressions.assert_not_called()
            self.assertEqual([c for c in calls if c[0] == "full"], [("full", 1000, 1)])

    def test_nonformal_diagnostic_never_writes_a_formal_ledger(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            with self.main_args(root, "diagnose", ("--diagnostic-mode", "group2_migrator")), \
                 patch.object(runner, "run_cmd", side_effect=self.cmd()), \
                 patch.object(runner, "ensure_device_preflight", return_value=(True, [])), \
                 patch.object(runner, "clean_transient_assets"), \
                 patch.object(runner, "generate_transient_assets"), \
                 patch.object(runner, "gradle_build_and_install"), \
                 patch.object(runner, "run_single_instrument", return_value={"instrumentationOk": True, "elapsedSeconds": 1}) as instrument:
                self.assertEqual(runner.main(), 0)
                instrument.assert_called_once()
                self.assertEqual(instrument.call_args.kwargs["args"]["m7Nonformal"], "true")
                self.assertEqual(instrument.call_args.kwargs["timeout"], 1800)
            self.assertFalse((root / "out/meta/run-ledger.json").exists())
            self.assertTrue((root / "out/meta/diagnostic-ledger.json").exists())


if __name__ == "__main__":
    unittest.main()
