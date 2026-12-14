#!/usr/bin/env python3
"""Host orchestrator for Kanata M7 Windows local Android full verification."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import pathlib
import re
import secrets
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from typing import Any

SERIAL = "emulator-5584"
TARGET_PKG = "com.yubin.formyself.m2qa"
TEST_PKG = "com.yubin.formyself.m2qa.test"
RUNNER = f"{TEST_PKG}/androidx.test.runner.AndroidJUnitRunner"
SDK_ROOT = pathlib.Path(r"E:\Android\Sdk")
ADB_EXE = str(SDK_ROOT / "platform-tools" / "adb.exe")
EMULATOR_EXE = str(SDK_ROOT / "emulator" / "emulator.exe")
AVD_ROOT = pathlib.Path(r"E:\Android\kanata-m7-avd-5584")
HW_QEMU_INI = AVD_ROOT / "avd" / "KanataM7Synthetic34.avd" / "hardware-qemu.ini"
SYSIMG_PROPS = SDK_ROOT / "system-images" / "android-34" / "google_apis" / "x86_64" / "source.properties"

TRANSIENT_ASSET_FILES = (
    "docs/qa/kanata-sqlite-m6/portable/m7-message-queries.json",
    "docs/qa/kanata-sqlite-m6/portable/m7-write-queries.json",
    "docs/qa/kanata-sqlite-m6/portable/m7-full-query-catalog.json",
    "tests/fixtures/m7-repository-probe.js",
    "tests/fixtures/m7-full-coverage-probe.js",
)

M7_SCALES = (1000, 10000, 100000)
M7_ROUNDS = (1, 2, 3, 4, 5)
DIAGNOSTIC_MODES = ("group2_migrator", "group2_two_worlds", "group3_restore")
NONFORMAL_PHASES = ("qualify", "diagnose")

REGRESSION_CLASSES = [
    ("app_ArchitectureContractTest", "com.yubin.formyself.ArchitectureContractTest", {}),
    ("app_ArchiveFileBatchTest", "com.yubin.formyself.ArchiveFileBatchTest", {}),
    ("app_KanataEventActionCompatibilityTest", "com.yubin.formyself.KanataEventActionCompatibilityTest", {}),
    ("app_KanataSqliteTransactionTest", "com.yubin.formyself.KanataSqliteTransactionTest", {}),
    ("app_TodoNativeTest", "com.yubin.formyself.TodoNativeTest", {}),
    ("m5_KanataM5CipherTest", "com.yubin.formyself.KanataM5CipherTest", {}),
    ("m6_KanataM603BridgeCapabilityTest", "com.yubin.formyself.KanataM603BridgeCapabilityTest", {}),
    ("m6_KanataM603CapacityBenchmarkTest", "com.yubin.formyself.KanataM603CapacityBenchmarkTest", {}),
    ("m6_KanataM603EndToEndRemediationTest", "com.yubin.formyself.KanataM603EndToEndRemediationTest", {}),
    ("m6_KanataM603N05DurableTxControlTest", "com.yubin.formyself.KanataM603N05DurableTxControlTest", {}),
    ("m6_KanataM603R2FinalRemediationTest", "com.yubin.formyself.KanataM603R2FinalRemediationTest", {}),
    ("m6_KanataM603R3AdmissionBarrierTest", "com.yubin.formyself.KanataM603R3AdmissionBarrierTest", {}),
    ("m6_KanataM603R3BackgroundWriterBarrierTest", "com.yubin.formyself.KanataM603R3BackgroundWriterBarrierTest", {}),
    ("m6_KanataM603R3WebViewWriterBarrierE2ETest", "com.yubin.formyself.KanataM603R3WebViewWriterBarrierE2ETest", {}),
    ("m6_KanataM603RestoreEngineAndCoordinatorTest", "com.yubin.formyself.KanataM603RestoreEngineAndCoordinatorTest", {}),
    ("m6_KanataM604PasswordRotationTest", "com.yubin.formyself.KanataM604PasswordRotationTest", {}),
    ("m6_KanataM604RotationFaultMatrixTest", "com.yubin.formyself.KanataM604RotationFaultMatrixTest", {}),
    ("m6_KanataM604WebViewRotationE2ETest", "com.yubin.formyself.KanataM604WebViewRotationE2ETest", {}),
    ("m6_KanataM605ComplianceAndIsolationTest", "com.yubin.formyself.KanataM605ComplianceAndIsolationTest", {}),
    ("m6_KanataM6AcBenchmarkTest", "com.yubin.formyself.KanataM6AcBenchmarkTest", {}),
    ("m6_KanataM6F02FaultMatrixTest", "com.yubin.formyself.KanataM6F02FaultMatrixTest", {}),
    ("m6_KanataM6Fix02FaultInjectionTest", "com.yubin.formyself.KanataM6Fix02FaultInjectionTest", {}),
    ("m6_KanataM6Fix03CommitAndLockTest", "com.yubin.formyself.KanataM6Fix03CommitAndLockTest", {}),
    ("m6_KanataM6Fix04StableLockTest", "com.yubin.formyself.KanataM6Fix04StableLockTest", {}),
    ("m6_KanataM6N01CryptoProbeTest", "com.yubin.formyself.KanataM6N01CryptoProbeTest", {}),
    ("m6_KanataM6N02SnapshotProbeTest", "com.yubin.formyself.KanataM6N02SnapshotProbeTest", {}),
    ("m6_KanataM6N03BoundedMemoryTest", "com.yubin.formyself.KanataM6N03BoundedMemoryTest", {}),
    ("m6_KanataM6N04SafLifecycleTest", "com.yubin.formyself.KanataM6N04SafLifecycleTest", {}),
    ("m6_KanataM6SchemeCInteropAndNegativeTest", "com.yubin.formyself.KanataM6SchemeCInteropAndNegativeTest", {}),
    ("m7_KanataM7CapacityTest", "com.yubin.formyself.KanataM7CapacityTest", {}),
]


def run_cmd(
    cmd: list[str],
    cwd: pathlib.Path,
    timeout: int = 300,
    env_override: dict[str, str] | None = None,
) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    env["ANDROID_SERIAL"] = SERIAL
    if env_override:
        env.update(env_override)
    return subprocess.run(
        cmd,
        cwd=str(cwd),
        env=env,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        timeout=timeout,
        check=False,
    )


def adb(args: list[str], cwd: pathlib.Path, timeout: int = 120) -> subprocess.CompletedProcess[str]:
    return run_cmd([ADB_EXE, "-s", SERIAL, *args], cwd=cwd, timeout=timeout)


def sha256_file(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def ensure_device_preflight(repo: pathlib.Path, meta_dir: pathlib.Path, emulator_log: pathlib.Path | None) -> tuple[bool, list[str]]:
    errors: list[str] = []
    devs = run_cmd([ADB_EXE, "devices", "-l"], cwd=repo, timeout=30)
    (meta_dir / "adb-devices.txt").write_text(devs.stdout + devs.stderr, encoding="utf-8")
    if f"{SERIAL} " not in devs.stdout and f"{SERIAL}\t" not in devs.stdout:
        errors.append(f"Isolated AVD {SERIAL} not present in adb devices")

    state = adb(["get-state"], cwd=repo, timeout=20)
    if state.returncode != 0 or state.stdout.strip() != "device":
        errors.append(f"{SERIAL} state={state.stdout.strip()} rc={state.returncode}")

    # Stabilization check (system_server PID unchanged across 3 samples + package service present)
    prev_pid = ""
    stable = 0
    for _ in range(18):
        pid_res = adb(["shell", "pidof", "system_server"], cwd=repo, timeout=15)
        svc_res = adb(["shell", "service", "check", "package"], cwd=repo, timeout=15)
        pid = pid_res.stdout.strip()
        if pid and pid == prev_pid and "Service package: found" in svc_res.stdout:
            stable += 1
            if stable >= 2:
                break
        else:
            stable = 0
        prev_pid = pid
        time.sleep(2)
    if stable < 2:
        errors.append(f"system_server stabilization did not converge on {SERIAL}")

    adb(["logcat", "-G", "16M"], cwd=repo, timeout=20)

    shell_probe = adb(
        [
            "shell",
            "cat /proc/meminfo; echo __SEP_ONLINE__; cat /sys/devices/system/cpu/online; "
            "echo __SEP_NPROC__; nproc; echo __SEP_CLKTICK__; getconf CLK_TCK; "
            "echo __SEP_3P__; pm list packages -3; echo __SEP_SU__; su 2000 cat /proc/1/stat >/dev/null 2>&1 && echo SU2000_OK || echo SU2000_FAIL",
        ],
        cwd=repo,
        timeout=30,
    )
    (meta_dir / "guest-probe-raw.txt").write_text(shell_probe.stdout + shell_probe.stderr, encoding="utf-8")

    getprop_res = adb(["shell", "getprop"], cwd=repo, timeout=30)
    (meta_dir / "guest-getprop.txt").write_text(getprop_res.stdout, encoding="utf-8")
    cpuinfo_res = adb(["shell", "cat /proc/cpuinfo"], cwd=repo, timeout=30)
    (meta_dir / "guest-cpuinfo.txt").write_text(cpuinfo_res.stdout, encoding="utf-8")
    webview_res = adb(["shell", "dumpsys webviewupdate"], cwd=repo, timeout=30)
    (meta_dir / "dumpsys-webview.txt").write_text(webview_res.stdout, encoding="utf-8")
    df_res = adb(["shell", "df -k /data"], cwd=repo, timeout=30)
    (meta_dir / "guest-df-data.txt").write_text(df_res.stdout, encoding="utf-8")

    sections = re.split(r"(?m)^__SEP_([A-Z0-9_]+)__\r?$", shell_probe.stdout)
    meminfo_raw = sections[0]
    (meta_dir / "guest-meminfo.txt").write_text(meminfo_raw, encoding="utf-8")

    section_map: dict[str, str] = {}
    for idx in range(1, len(sections) - 1, 2):
        section_map[sections[idx]] = sections[idx + 1].strip()

    cpu_online = section_map.get("ONLINE", "")
    nproc_s = section_map.get("NPROC", "")
    clk_tck_s = section_map.get("CLKTICK", "")
    pkg_3p_raw = section_map.get("3P", "")
    su_probe = section_map.get("SU", "")

    mem_match = re.search(r"^MemTotal:\s+(\d+)\s+kB", meminfo_raw, re.M)
    memtotal_kib = int(mem_match.group(1)) if mem_match else -1

    def get_prop(key: str) -> str:
        m = re.search(rf"^\[{re.escape(key)}\]: \[([^\]]*)\]", getprop_res.stdout, re.M)
        return m.group(1).strip() if m else ""

    sdk = get_prop("ro.build.version.sdk")
    release = get_prop("ro.build.version.release")
    abi = get_prop("ro.product.cpu.abi")
    fingerprint = get_prop("ro.build.fingerprint")
    pkg_3p = [line.strip() for line in pkg_3p_raw.splitlines() if line.strip() and not line.strip().startswith(f"package:{TARGET_PKG}")]

    hw_text = HW_QEMU_INI.read_text(encoding="utf-8", errors="replace") if HW_QEMU_INI.is_file() else ""
    (meta_dir / "hardware-qemu.ini").write_text(hw_text, encoding="utf-8")
    hw_ram_m = re.search(r"hw\.ramSize\s*=\s*(\d+)", hw_text)
    hw_cpu_m = re.search(r"hw\.cpu\.ncore\s*=\s*(\d+)", hw_text)
    hw_ram = int(hw_ram_m.group(1)) if hw_ram_m else -1
    hw_cpu = int(hw_cpu_m.group(1)) if hw_cpu_m else -1

    emu_ver_res = run_cmd([EMULATOR_EXE, "-version"], cwd=repo, timeout=30)
    (meta_dir / "emulator-version.txt").write_text(emu_ver_res.stdout + emu_ver_res.stderr, encoding="utf-8")
    sysimg_text = SYSIMG_PROPS.read_text(encoding="utf-8", errors="replace") if SYSIMG_PROPS.is_file() else ""
    (meta_dir / "system-image-source.properties").write_text(sysimg_text, encoding="utf-8")

    whpx_confirmed = False
    emu_log_excerpt = ""
    if emulator_log and emulator_log.is_file():
        emu_raw = emulator_log.read_text(encoding="utf-8", errors="replace")
        whpx_confirmed = ("WHPX" in emu_raw) or ("Windows Hypervisor Platform" in emu_raw)
        emu_log_excerpt = "\n".join(emu_raw.splitlines()[:120])
        (meta_dir / "emulator-daemon-head.txt").write_text(emu_log_excerpt, encoding="utf-8")
    accel_check = run_cmd([EMULATOR_EXE, "-accel-check"], cwd=repo, timeout=30)
    (meta_dir / "emulator-accel-check.txt").write_text(accel_check.stdout + accel_check.stderr, encoding="utf-8")
    if "WHPX" in accel_check.stdout:
        whpx_confirmed = True

    if sdk != "34" or release != "14":
        errors.append(f"Expected Android 14 / API 34, got release={release} sdk={sdk}")
    if abi != "x86_64":
        errors.append(f"Expected x86_64, got {abi}")
    if not (1572864 <= memtotal_kib <= 2097152):
        errors.append(f"Guest MemTotal {memtotal_kib} KiB out of [1572864, 2097152]")
    if cpu_online != "0-3" or nproc_s != "4":
        errors.append(f"Expected cpu online 0-3 / nproc 4, got {cpu_online} / {nproc_s}")
    if hw_ram != 2048 or hw_cpu != 4:
        errors.append(f"hardware-qemu.ini mismatch: hw.ramSize={hw_ram} hw.cpu.ncore={hw_cpu}")
    if pkg_3p:
        errors.append(f"Non-empty unrelated 3P packages: {pkg_3p}")
    if not whpx_confirmed:
        errors.append("WHPX acceleration not confirmed in emulator log or -accel-check")

    env_result = {
        "status": "PASSED" if not errors else "FAILED",
        "serial": SERIAL,
        "observed": {
            "sdk": int(sdk) if sdk.isdigit() else sdk,
            "release": release,
            "abi": abi,
            "fingerprint": fingerprint,
            "memtotal_kib": memtotal_kib,
            "cpu_online": cpu_online,
            "nproc": int(nproc_s) if nproc_s.isdigit() else nproc_s,
            "clk_tck": int(clk_tck_s) if clk_tck_s.isdigit() else clk_tck_s,
            "su2000": su_probe,
            "third_party_packages": pkg_3p,
        },
        "errors": errors,
    }
    launch_result = {
        "status": "PASSED" if (not errors and hw_ram == 2048 and hw_cpu == 4 and whpx_confirmed) else "FAILED",
        "observed": {
            "avdRoot": str(AVD_ROOT),
            "hw_ram_size_mib": hw_ram,
            "hw_cpu_ncore": hw_cpu,
            "whpxConfirmed": whpx_confirmed,
            "emulatorVersionRaw": emu_ver_res.stdout.strip(),
            "sysimgRevision": sysimg_text.strip(),
        },
    }
    (meta_dir / "environment-result.json").write_text(json.dumps(env_result, indent=2) + "\n", encoding="utf-8")
    (meta_dir / "emulator-launch-postboot.json").write_text(json.dumps(launch_result, indent=2) + "\n", encoding="utf-8")
    return len(errors) == 0, errors


def clean_transient_assets(repo: pathlib.Path) -> None:
    for rel in TRANSIENT_ASSET_FILES:
        p = repo / rel
        if p.exists():
            p.unlink()


def generate_transient_assets(repo: pathlib.Path, candidate_sha: str, meta_dir: pathlib.Path) -> None:
    clean_transient_assets(repo)
    gen_dir = meta_dir / "generated-assets"
    gen_dir.mkdir(parents=True, exist_ok=True)
    for name in ("repository-manifest.json", "full-coverage-manifest.json"):
        mp = gen_dir / name
        if mp.exists():
            mp.unlink()

    js = """
import { createHash } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { KANATA_SCHEMA_MIGRATIONS } from './src/features/chat/storage/sqlite/kanataSchema.js';
import { messageQueries, messageWrites } from './src/features/chat/storage/sqlite/kanataRepositorySql.js';
import { messageSnapshotDdl, messageSnapshotQueries, messageSnapshotWrites } from './src/features/chat/storage/sqlite/kanataMessageSnapshot.js';
import { memoryQueries } from './src/features/chat/storage/sqlite/kanataMemoryRepository.js';

const msgOut = {
  recentTranscript: messageQueries.recentTranscript,
  olderTranscript: messageQueries.olderTranscript,
  startingAtTranscript: messageQueries.startingAtTranscript,
  transcriptAnchor: messageQueries.transcriptAnchor,
  count: messageQueries.count,
  insert: messageWrites.insert,
};
const writeOut = {
  count: messageQueries.count,
  getTranscript: messageQueries.getTranscript,
  insert: messageWrites.insert,
  revise: messageWrites.revise,
  redact: messageWrites.redact,
  auditDdl: messageSnapshotDdl[0],
  auditSupport: messageSnapshotQueries[0],
  auditStage: messageSnapshotWrites[0],
  revisionAudit: messageSnapshotWrites[1],
  auditClear: messageSnapshotWrites[3],
};
const memSourceSql = memoryQueries.find(q => q.includes('FROM memory_sources') && q.includes('ORDER BY message_id LIMIT 51'));
if (!memSourceSql) throw new Error('Missing memorySourcePage SQL');
const schemaJournal = KANATA_SCHEMA_MIGRATIONS.map(({ version, name, statements }) => ({
  version,
  name,
  checksum: createHash('sha256').update(JSON.stringify([version, name, statements]), 'utf8').digest('hex'),
}));
const fullCatalogOut = {
  recentTranscript: messageQueries.recentTranscript,
  olderTranscript: messageQueries.olderTranscript,
  startingAtTranscript: messageQueries.startingAtTranscript,
  transcriptAnchor: messageQueries.transcriptAnchor,
  history: messageQueries.history,
  count: messageQueries.count,
  memorySourcePage: memSourceSql,
  schemaJournal,
};
for (const obj of [msgOut, writeOut, fullCatalogOut]) {
  if (Object.values(obj).some(v => (typeof v !== 'string' || !v.length) && !Array.isArray(v))) {
    throw new Error('INVALID_SQL_CATALOG_EXPORT');
  }
}
writeFileSync('docs/qa/kanata-sqlite-m6/portable/m7-message-queries.json', JSON.stringify(msgOut) + '\\n', { flag: 'wx' });
writeFileSync('docs/qa/kanata-sqlite-m6/portable/m7-write-queries.json', JSON.stringify(writeOut) + '\\n', { flag: 'wx' });
writeFileSync('docs/qa/kanata-sqlite-m6/portable/m7-full-query-catalog.json', JSON.stringify(fullCatalogOut) + '\\n', { flag: 'wx' });
"""
    r = run_cmd(["node.exe", "--input-type=module", "-e", js], cwd=repo, timeout=60)
    if r.returncode != 0:
        raise RuntimeError(f"Failed SQL catalog export: {r.stderr}\n{r.stdout}")

    r_repo = run_cmd(
        [
            "node.exe",
            "docs/qa/kanata-sqlite-m7/build-repository-probe.mjs",
            candidate_sha,
            "tests/fixtures/m7-repository-probe.js",
            str(gen_dir / "repository-manifest.json"),
        ],
        cwd=repo,
        timeout=120,
    )
    if r_repo.returncode != 0:
        raise RuntimeError(f"build-repository-probe failed: {r_repo.stderr}\n{r_repo.stdout}")

    r_full = run_cmd(
        [
            "node.exe",
            "docs/qa/kanata-sqlite-m7/build-full-coverage-probe.mjs",
            candidate_sha,
            "tests/fixtures/m7-full-coverage-probe.js",
            str(gen_dir / "full-coverage-manifest.json"),
        ],
        cwd=repo,
        timeout=120,
    )
    if r_full.returncode != 0:
        raise RuntimeError(f"build-full-coverage-probe failed: {r_full.stderr}\n{r_full.stdout}")

    for rel in TRANSIENT_ASSET_FILES:
        src = repo / rel
        shutil.copy2(src, gen_dir / src.name)


def gradle_build_and_install(repo: pathlib.Path, candidate_sha: str, meta_dir: pathlib.Path) -> dict[str, Any]:
    android_dir = repo / "android"
    gradle_cmd = [
        str(android_dir / "gradlew.bat"),
        "--no-daemon",
        "--max-workers=2",
        "-Dorg.gradle.jvmargs=-Xmx1536m",
        "-Pkotlin.compiler.execution.strategy=in-process",
        "-PkanataM2Synthetic=true",
        "-PkanataM5Synthetic=true",
        "-PkanataM6Synthetic=true",
    ]
    res_build = run_cmd(
        [*gradle_cmd, ":app:testDebugUnitTest", ":app:assembleDebug", ":app:assembleDebugAndroidTest"],
        cwd=android_dir,
        timeout=900,
    )
    (meta_dir / "gradle-build.log").write_text(res_build.stdout + res_build.stderr, encoding="utf-8")
    if res_build.returncode != 0:
        raise RuntimeError(f"Gradle build/unit test failed (rc={res_build.returncode}). See meta/gradle-build.log")

    res_rel = run_cmd([*gradle_cmd, ":app:assembleRelease"], cwd=android_dir, timeout=180)
    (meta_dir / "gradle-release-guard.log").write_text(res_rel.stdout + res_rel.stderr, encoding="utf-8")
    if res_rel.returncode == 0:
        raise RuntimeError("SECURITY BREACH: :app:assembleRelease unexpectedly succeeded with synthetic flags!")

    app_apk = android_dir / "app/build/outputs/apk/debug/app-debug.apk"
    test_apk = android_dir / "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
    app_sha = sha256_file(app_apk)
    test_sha = sha256_file(test_apk)

    # Single install onto emulator-5584 and cryptographic verification of installed APKs
    for apk_path in (app_apk, test_apk):
        inst = adb(["install", "-r", "-t", str(apk_path)], cwd=repo, timeout=180)
        if inst.returncode != 0 or "Success" not in inst.stdout:
            raise RuntimeError(f"APK install failed for {apk_path.name}: {inst.stdout}\n{inst.stderr}")

    def verify_remote_sha(pkg: str, expected: str) -> str:
        p_res = adb(["shell", "pm", "path", pkg], cwd=repo, timeout=30)
        path_line = p_res.stdout.strip()
        if not path_line.startswith("package:"):
            raise RuntimeError(f"Cannot resolve installed path for {pkg}: {path_line}")
        remote_path = path_line[len("package:"):].strip()
        s_res = adb(["shell", "sha256sum", remote_path], cwd=repo, timeout=60)
        remote_sha = s_res.stdout.strip().split()[0] if s_res.stdout.strip() else ""
        if remote_sha != expected:
            raise RuntimeError(f"Installed {pkg} sha256 mismatch: remote={remote_sha} != host={expected}")
        return remote_sha

    verify_remote_sha(TARGET_PKG, app_sha)
    verify_remote_sha(TEST_PKG, test_sha)

    info = {
        "testedCodeSha": candidate_sha,
        "gitTree": run_cmd(["git", "rev-parse", "HEAD^{tree}"], cwd=repo, timeout=20).stdout.strip(),
        "appApkPath": str(app_apk),
        "testApkPath": str(test_apk),
        "appApkSha256": app_sha,
        "testApkSha256": test_sha,
        "unitTestPassed": True,
        "releaseGuardBlocked": res_rel.returncode != 0,
        "installedVerified": True,
    }
    (meta_dir / "apk-hashes.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")
    return info


def force_stop_and_verify_clean_pids(repo: pathlib.Path, clear_data: bool) -> bool:
    adb(["shell", "am", "force-stop", TARGET_PKG], cwd=repo, timeout=30)
    adb(["shell", "am", "force-stop", TEST_PKG], cwd=repo, timeout=30)
    if clear_data:
        adb(["shell", "pm", "clear", TARGET_PKG], cwd=repo, timeout=30)
        adb(["shell", "am", "force-stop", TARGET_PKG], cwd=repo, timeout=30)
        adb(["shell", "am", "force-stop", TEST_PKG], cwd=repo, timeout=30)
    deadline = time.time() + 15.0
    while time.time() < deadline:
        ps = adb(["shell", "ps -A -o PID,NAME,ARGS"], cwd=repo, timeout=20)
        active = [
            line for line in ps.stdout.splitlines()
            if TARGET_PKG in line
        ]
        if not active:
            return True
        time.sleep(0.3)
    return False


def parse_instrumentation_result(stdout: str) -> tuple[bool, int, list[dict[str, Any]]]:
    tests: list[dict[str, Any]] = []
    cur: dict[str, Any] = {}
    ok_line = re.search(r"OK \((\d+) tests?\)", stdout)
    instr_code_m = re.search(r"INSTRUMENTATION_CODE:\s*(-?\d+)", stdout)
    # Collect status blocks from `am instrument -r`
    for line in stdout.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            kv = line[len("INSTRUMENTATION_STATUS: "):]
            if "=" in kv:
                k, v = kv.split("=", 1)
                cur[k.strip()] = v.strip()
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line[len("INSTRUMENTATION_STATUS_CODE: "):].strip())
            cname = cur.get("class")
            tname = cur.get("test")
            if cname and tname and code != 1:
                tests.append({
                    "class": cname,
                    "test": tname,
                    "statusCode": code,
                    "passed": code == 0,
                    "stack": cur.get("stack", ""),
                })
            cur = {}
    instr_code = int(instr_code_m.group(1)) if instr_code_m else 0
    passed = (instr_code == -1) and (ok_line is not None or (tests and all(t["passed"] for t in tests))) and ("FAILURES!!!" not in stdout)
    return passed, instr_code, tests


def write_junit_xml(out_path: pathlib.Path, suite_name: str, duration_s: float, passed: bool, tests: list[dict[str, Any]], raw_stdout: str) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    if not tests:
        tests = [{"class": suite_name, "test": suite_name, "passed": passed, "stack": "" if passed else raw_stdout[-2000:]}]
    failures = sum(1 for t in tests if not t["passed"])
    root = ET.Element(
        "testsuite",
        attrib={
            "name": suite_name,
            "tests": str(len(tests)),
            "failures": str(failures),
            "errors": "0",
            "skipped": "0",
            "time": f"{duration_s:.3f}",
        },
    )
    for t in tests:
        tc = ET.SubElement(
            root,
            "testcase",
            attrib={"classname": str(t["class"]), "name": str(t["test"]), "time": f"{duration_s / max(1, len(tests)):.3f}"},
        )
        if not t["passed"]:
            fail = ET.SubElement(tc, "failure", attrib={"message": "instrumentation assertion or crash"})
            fail.text = t.get("stack") or raw_stdout[-2000:]
    ET.ElementTree(root).write(out_path, encoding="utf-8", xml_declaration=True)


def run_single_instrument(
    repo: pathlib.Path,
    run_root: pathlib.Path,
    rel_log_path: str,
    junit_path: pathlib.Path,
    suite_name: str,
    target_class: str,
    args: dict[str, str],
    clear_data_before: bool,
    timeout: int = 900,
) -> dict[str, Any]:
    host_clean = force_stop_and_verify_clean_pids(repo, clear_data=clear_data_before)
    adb(["logcat", "-c"], cwd=repo, timeout=20)

    cmd = ["shell", "am", "instrument", "-w", "-r"]
    for k, v in args.items():
        cmd.extend(["-e", k, v])
    cmd.extend(["-e", "class", target_class, RUNNER])

    t0 = time.monotonic()
    res = adb(cmd, cwd=repo, timeout=timeout)
    elapsed_s = time.monotonic() - t0

    logcat_res = adb(["logcat", "-d", "-v", "threadtime"], cwd=repo, timeout=60)
    log_file = run_root / rel_log_path
    log_file.parent.mkdir(parents=True, exist_ok=True)
    combined = (
        f"=== HOST_CLEAN_BEFORE={host_clean} CLEAR_DATA={clear_data_before} ===\n"
        f"=== COMMAND: {' '.join(cmd)} ===\n"
        f"=== EXIT_CODE: {res.returncode} ELAPSED_S: {elapsed_s:.3f} ===\n"
        "=== INSTRUMENTATION_STDOUT ===\n"
        + res.stdout
        + "\n=== INSTRUMENTATION_STDERR ===\n"
        + res.stderr
        + "\n=== LOGCAT ===\n"
        + logcat_res.stdout
    )
    log_file.write_text(combined, encoding="utf-8")

    passed, instr_code, parsed_tests = parse_instrumentation_result(res.stdout)
    write_junit_xml(junit_path, suite_name, elapsed_s, passed and res.returncode == 0, parsed_tests, res.stdout + "\n" + res.stderr)

    # Clean processes after test finishes too
    force_stop_and_verify_clean_pids(repo, clear_data=False)
    return {
        "exitCode": res.returncode,
        "instrumentationCode": instr_code,
        "instrumentationOk": bool(passed and res.returncode == 0),
        "hostForceStoppedClean": host_clean,
        "elapsedSeconds": round(elapsed_s, 3),
        "logPath": rel_log_path,
        "junitPath": str(junit_path.relative_to(run_root)),
        "parsedTestsCount": len(parsed_tests),
    }


def make_token(candidate_sha: str, mode: str, scale: int, rnd: int) -> str:
    return f"{candidate_sha}:{mode}-{scale}-{rnd}:{secrets.token_hex(16)}"


def run_m7_tier_round(
    repo: pathlib.Path,
    run_root: pathlib.Path,
    candidate_sha: str,
    phase: str,
    scale: int,
    rnd: int,
    ledger: list[dict[str, Any]],
    only_mode: str | None = None,
) -> list[str]:
    failures: list[str] = []
    specs = [
        ("group1Seed", "group1_seed", True, 600),
        ("group1ColdAndReads", "group1_cold_and_reads", False, 900),
        ("group2Writes", "group2_writes", True, 900),
        ("group2Migrator", "group2_migrator", True, 1200),
        ("group2TwoWorlds", "group2_two_worlds", True, 900),
        ("group3Backup", "group3_backup", True, 900),
        ("group3Restore", "group3_restore", True, 1200),
        ("group3Rotation", "group3_rotation", True, 1200),
    ]
    for method, mode, clear_before, tmo in specs:
        if only_mode is not None and mode != only_mode:
            continue
        tok = make_token(candidate_sha, mode, scale, rnd)
        extra_args = {
            "m7Scale": str(scale), "m7Round": str(rnd), "m7Token": tok,
        }
        if phase in NONFORMAL_PHASES:
            extra_args["m7Nonformal"] = "true"
            if mode in DIAGNOSTIC_MODES:
                tmo = 1800
        if phase == "full" and scale == 100000 and mode in ("group2_migrator", "group2_two_worlds"):
            # Leave 300 s for setup, log collection and teardown beyond the 900 s WebView observation.
            tmo = 1200
            print(f"[formal-watchdog] {mode} scale={scale} jsObservation=900s hostInstrumentation={tmo}s", flush=True)
        rel_log = f"logs/{phase}/{mode}_s{scale}_r{rnd}.log"
        junit_p = run_root / "junit" / phase / f"{mode}_s{scale}_r{rnd}.xml"
        res = run_single_instrument(
            repo=repo,
            run_root=run_root,
            rel_log_path=rel_log,
            junit_path=junit_p,
            suite_name=f"KanataM7FullCoverageTest.{method}[{scale}-r{rnd}]",
            target_class=f"com.yubin.formyself.KanataM7FullCoverageTest#{method}",
            args=extra_args,
            clear_data_before=clear_before,
            timeout=tmo,
        )
        entry = {
            "phase": phase,
            "method": method,
            "expectedMode": mode,
            "scale": scale,
            "round": rnd,
            "token": tok,
            **res,
        }
        ledger.append(entry)
        print(f"[{phase}] {mode} scale={scale} r={rnd} -> ok={entry['instrumentationOk']} ({entry['elapsedSeconds']}s)", flush=True)
        if not entry["instrumentationOk"]:
            failures.append(f"{phase}/{mode}/s={scale}/r={rnd}")
    return failures


def run_regressions(repo: pathlib.Path, run_root: pathlib.Path, candidate_sha: str, meta_dir: pathlib.Path, npm_ok: bool) -> dict[str, Any]:
    results: list[dict[str, Any]] = [
        {"name": "host_npm_run_check", "passed": npm_ok},
        {"name": "gradle_testDebugUnitTest", "passed": True},
        {"name": "gradle_assembleRelease_blocked", "passed": True},
    ]
    failed_checks: list[str] = [] if npm_ok else ["host_npm_run_check"]

    for name, cls_name, extra_args in REGRESSION_CLASSES:
        rel_log = f"logs/regressions/{name}.log"
        junit_p = run_root / "junit" / "regressions" / f"{name}.xml"
        r = run_single_instrument(
            repo=repo,
            run_root=run_root,
            rel_log_path=rel_log,
            junit_path=junit_p,
            suite_name=name,
            target_class=cls_name,
            args=extra_args,
            clear_data_before=True,
            timeout=1200,
        )
        ok = bool(r["instrumentationOk"])
        results.append({"name": name, "class": cls_name, **r, "passed": ok})
        print(f"[regression] {name} -> ok={ok} ({r['elapsedSeconds']}s)", flush=True)
        if not ok:
            failed_checks.append(name)

    # Also run CI M7 write/repository suites once at each scale (1 round each) as regression confirmation
    for s in M7_SCALES:
        m_map = {1000: "m7_writes_1k", 10000: "m7_writes_10k", 100000: "m7_writes_100k"}[s]
        name = f"m7_KanataM7WriteCapacityTest_{s}"
        tok = f"{candidate_sha}:write-{s}:{secrets.token_hex(16)}"
        r = run_single_instrument(
            repo, run_root, f"logs/regressions/{name}.log",
            run_root / "junit" / "regressions" / f"{name}.xml",
            name, f"com.yubin.formyself.KanataM7WriteCapacityTest#{m_map}",
            {"m7WriteEvidenceToken": tok}, True, 900,
        )
        ok = bool(r["instrumentationOk"])
        results.append({"name": name, "token": tok, **r, "passed": ok})
        print(f"[regression] {name} -> ok={ok} ({r['elapsedSeconds']}s)", flush=True)
        if not ok:
            failed_checks.append(name)

        repo_name = f"m7_KanataM7RepositoryCapacityTest_{s}"
        repo_tok = f"{candidate_sha}:repository-{s}-1:{secrets.token_hex(16)}"
        r_rep = run_single_instrument(
            repo, run_root, f"logs/regressions/{repo_name}.log",
            run_root / "junit" / "regressions" / f"{repo_name}.xml",
            repo_name, "com.yubin.formyself.KanataM7RepositoryCapacityTest#m7_repository_batch128",
            {"m7RepositoryEvidenceToken": repo_tok}, True, 900,
        )
        ok_rep = bool(r_rep["instrumentationOk"])
        results.append({"name": repo_name, "token": repo_tok, **r_rep, "passed": ok_rep})
        print(f"[regression] {repo_name} -> ok={ok_rep} ({r_rep['elapsedSeconds']}s)", flush=True)
        if not ok_rep:
            failed_checks.append(repo_name)

    summary = {
        "allPassed": len(failed_checks) == 0,
        "totalSuites": len(results),
        "failedChecks": failed_checks,
        "suites": results,
    }
    (meta_dir / "regressions-summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    return summary


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo", type=pathlib.Path, required=True)
    parser.add_argument("--out", type=pathlib.Path, required=True)
    parser.add_argument("--phase", choices=("smoke", "qualify", "diagnose", "full"), required=True)
    parser.add_argument("--diagnostic-mode", choices=DIAGNOSTIC_MODES)
    parser.add_argument("--emulator-log", type=pathlib.Path, default=None)
    args = parser.parse_args()
    if (args.phase == "diagnose") != (args.diagnostic_mode is not None):
        parser.error("--phase diagnose requires --diagnostic-mode, which is not allowed for other phases")

    repo = args.repo.resolve()
    run_root = args.out.resolve()
    meta_dir = run_root / "meta"
    if run_root.exists() and (not run_root.is_dir() or any(run_root.iterdir())):
        print("Output path must be new or empty; original run artifacts were not changed.", file=sys.stderr)
        return 2

    candidate_sha = run_cmd(["git", "rev-parse", "HEAD"], cwd=repo, timeout=20).stdout.strip()
    if not re.fullmatch(r"[0-9a-f]{40}", candidate_sha):
        raise RuntimeError(f"Invalid git HEAD SHA: {candidate_sha}")

    git_status = run_cmd(["git", "status", "--porcelain=v1", "--untracked-files=all"],
                         cwd=repo, timeout=30)
    if git_status.returncode != 0 or (args.phase != "smoke" and git_status.stdout.strip()):
        print("Cannot start from an unverified Git status; non-smoke phases require a clean candidate.",
              file=sys.stderr)
        return 2
    meta_dir.mkdir(parents=True, exist_ok=True)
    (meta_dir / "git-status-start.txt").write_text(git_status.stdout, encoding="utf-8")

    preflight_ok, preflight_errs = ensure_device_preflight(repo, meta_dir, args.emulator_log)
    if not preflight_ok:
        print(f"PREFLIGHT FAILED: {preflight_errs}", file=sys.stderr)
        return 2

    clean_transient_assets(repo)
    npm_path = meta_dir / "npm-check.log"
    try:
        npm_res = run_cmd(["npm.cmd", "run", "check"], cwd=repo, timeout=1800)
    except subprocess.TimeoutExpired as exc:
        def as_text(value):
            return value.decode("utf-8", errors="replace") if isinstance(value, bytes) else (value or "")
        npm_path.write_text(as_text(exc.stdout) + as_text(exc.stderr) + "\nHost check timed out.\n", encoding="utf-8")
        print("npm run check timed out before device testing; see meta/npm-check.log.", file=sys.stderr)
        return 1
    npm_path.write_text(npm_res.stdout + npm_res.stderr, encoding="utf-8")
    npm_ok = npm_res.returncode == 0
    if not npm_ok:
        print("npm run check failed before device testing; see meta/npm-check.log.", file=sys.stderr)
        return 1

    generate_transient_assets(repo, candidate_sha, meta_dir)
    gradle_build_and_install(repo, candidate_sha, meta_dir)

    if args.phase == "diagnose":
        diag: list[dict[str, Any]] = []
        try:
            failures = run_m7_tier_round(repo, run_root, candidate_sha, "diagnose",
                                         100000, 1, diag, only_mode=args.diagnostic_mode)
            return 1 if failures or len(diag) != 1 else 0
        finally:
            (meta_dir / "diagnostic-ledger.json").write_text(json.dumps(diag, indent=2) + "\n", encoding="utf-8")
            clean_transient_assets(repo)

    ledger: list[dict[str, Any]] = []
    # Always run 1k smoke FIRST in isolated logs/smoke/ (never counted as a valid round!)
    smoke_failures = run_m7_tier_round(repo, run_root, candidate_sha, "smoke", 1000, 0, ledger)
    (meta_dir / "run-ledger.json").write_text(json.dumps(ledger, indent=2) + "\n", encoding="utf-8")

    if args.phase == "smoke":
        # Quick M5 cipher sanity smoke too
        smoke_m5 = run_single_instrument(
            repo, run_root, "logs/smoke/m5_cipher.log",
            run_root / "junit" / "smoke" / "m5_cipher.xml",
            "KanataM5CipherTest", "com.yubin.formyself.KanataM5CipherTest",
            {}, True, 300,
        )
        print(f"[smoke] m5_cipher -> ok={smoke_m5['instrumentationOk']}", flush=True)
        clean_transient_assets(repo)
        return 0 if (not smoke_failures and smoke_m5["instrumentationOk"] and npm_ok) else 1

    if smoke_failures:
        print(f"SMOKE FAILED BEFORE FULL RUN: {smoke_failures}", file=sys.stderr)
        clean_transient_assets(repo)
        return 1

    qualification: list[dict[str, Any]] = []
    qualification_path = meta_dir / "qualification-ledger.json"
    qualified = False
    try:
        for scale in M7_SCALES:
            failures = run_m7_tier_round(repo, run_root, candidate_sha, "qualify", scale, 1, qualification)
            if failures:
                print(f"QUALIFICATION FAILED BEFORE FULL RUN: {failures}", file=sys.stderr)
                return 1
        qualified = len(qualification) == 8 * len(M7_SCALES)
        if not qualified or args.phase == "qualify":
            return 0 if qualified else 1
    finally:
        qualification_path.write_text(json.dumps(qualification, indent=2) + "\n", encoding="utf-8")
        if args.phase == "qualify" or not qualified:
            clean_transient_assets(repo)

    for rnd in M7_ROUNDS:
        for scale in M7_SCALES:
            failures = run_m7_tier_round(repo, run_root, candidate_sha, "full", scale, rnd, ledger)
            (meta_dir / "run-ledger.json").write_text(json.dumps(ledger, indent=2) + "\n", encoding="utf-8")
            if failures:
                print(f"FULL RUN STOPPED AFTER FAILED TIER: {failures}", file=sys.stderr)
                clean_transient_assets(repo)
                return 1

    run_regressions(repo, run_root, candidate_sha, meta_dir, npm_ok)
    clean_transient_assets(repo)

    agg_res = run_cmd(
        [
            sys.executable,
            "docs/qa/kanata-sqlite-m7/windows_m7_aggregate.py",
            str(run_root),
            "--json-out",
            str(run_root / "report.json"),
            "--md-out",
            str(run_root / "report.md"),
        ],
        cwd=repo,
        timeout=120,
    )
    print(agg_res.stdout)
    if agg_res.stderr:
        print(agg_res.stderr, file=sys.stderr)
    return agg_res.returncode


if __name__ == "__main__":
    sys.exit(main())
