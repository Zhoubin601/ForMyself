#!/usr/bin/env bash
set -euo pipefail

API_LEVEL="${1:-unknown}"
MODE="${2:-full}"
ARTIFACT_DIR="docs/qa/kanata-sqlite-m6/ci-artifacts/api-${API_LEVEL}"
mkdir -p "$ARTIFACT_DIR"

if [ -f release-block-check.log ]; then
  cp release-block-check.log "$ARTIFACT_DIR/release-block-check.log"
fi

collect_ci_artifacts() {
  local exit_code=$?
  set +e
  adb logcat -d > "$ARTIFACT_DIR/adb-logcat.txt" 2>&1 || true

  python3 - "$ARTIFACT_DIR" "$API_LEVEL" "$MODE" <<'PYEOF' || true
import json, re, statistics, sys
from pathlib import Path

art = Path(sys.argv[1])
api = sys.argv[2]
mode = sys.argv[3] if len(sys.argv) > 3 else "full"
logcat_path = art / "adb-logcat.txt"
if not logcat_path.exists():
    sys.exit(0)

text = logcat_path.read_text(encoding="utf-8", errors="replace")

m6_probes = {}
bridge = {}
faults = {}
raw_samples = []
bench_summaries = {}
n03_expected_path = (
    "IMPORT_BEGIN", "IMPORT_INPUT_OPENED", "IMPORT_INITIAL_INPUT_READ",
    "IMPORT_HEADER_ACCEPTED", "IMPORT_ENVELOPE_OPEN_BEGIN", "IMPORT_ENVELOPE_OPEN_RETURNED",
    "IMPORT_ENVELOPE_ACCEPTED", "IMPORT_MANIFEST_ACCEPTED",
    "IMPORT_ROWS_DB_OPEN_BEGIN", "IMPORT_ROWS_DB_OPEN_DONE", "IMPORT_ROWS_SCHEMA_READY",
    "IMPORT_STAGE_TRANSACTION_BEGAN", "IMPORT_STAGE_TRANSACTION_COMMITTED",
    "IMPORT_DONE", "TARGET_READBACK_BEGIN", "TARGET_READBACK_DONE",
)
n03_paths = []
n03_latest_by_process = {}

line_re = re.compile(r"^\d{2}-\d{2}\s+\S+\s+(\d+)\s+\d+\s+[A-Z]\s+(KanataM6\w+)\s*:\s*(.*)$")
for line in text.splitlines():
    m = line_re.match(line)
    if not m:
        continue
    process_id, tag, msg = m.groups()
    if "=" not in msg:
        continue
    k, v_str = msg.split("=", 1)
    k = k.strip()
    if tag == "KanataM6N03" and k == "N03_PHASE":
        phase = v_str.strip()
        if phase == n03_expected_path[0]:
            phases = []
            n03_paths.append(phases)
            n03_latest_by_process[process_id] = phases
        phases = n03_latest_by_process.get(process_id)
        if phases is not None and phase in n03_expected_path:
            phases.append(phase)
        continue
    try:
        v = json.loads(v_str)
    except Exception:
        v = v_str
    if tag in ("KanataM6N01", "KanataM6N02", "KanataM6N03", "KanataM6N04", "KanataM6SchemeC"):
        m6_probes.setdefault(tag, {})[k] = v
        if k in ("N03_BRIDGE_AND_WEBVIEW", "N03_LONG_FIELDS_AND_BOUNDED_MEMORY"):
            bridge[k] = v
    elif tag in ("KanataM6F02", "KanataM6Fix02", "KanataM6Fix03", "KanataM6Fix04", "KanataM603", "KanataM603Bridge", "KanataM603N05", "KanataM603E2E", "KanataM603R2", "KanataM603R3", "KanataM603R3Bg", "KanataM603R3E2E", "KanataM604", "KanataM604Fault", "KanataM604WebE2E", "KanataM605"):
        faults.setdefault(tag, {})[k] = v
        if k in ("P1_03", "M603_BRIDGE_CAPABILITY", "E2E_01_REAL_BRIDGE_SAF_RESTORE", "R01_R03_REAL_APP_WEBVIEW_E2E", "R3_WEBVIEW_WRITER_BARRIER_E2E", "M604_SIGKILL_AFTER_NATIVE_DECISION_E2E"):
            bridge[k] = v
    elif tag in ("KanataM603Bench", "KanataM604Bench"):
        bench_summaries[k] = v
    elif tag == "KanataM6Bench":
        if k.startswith("SAMPLE_"):
            scale = k.split("_", 1)[1]
            if isinstance(v, dict):
                v["scale"] = int(scale)
                raw_samples.append(v)
        elif k.startswith("BENCH_SUMMARY_"):
            bench_summaries[k] = v

(art / "m6-test-results.json").write_text(
    json.dumps({"apiLevel": api, "probes": m6_probes}, indent=2) + "\n", encoding="utf-8"
)
# These fixed diagnostic labels supplement the instrumentation result.
# A begin and its readback must come from the same process. Process IDs are
# used only to group events and are not emitted; no payloads are copied.
(art / "n03-import-trace.json").write_text(
    json.dumps({
        "apiLevel": api,
        "mode": mode,
        "diagnosticOnly": True,
        "attempts": [
            {"phases": phases, "orderedReadbackObserved": tuple(phases) == n03_expected_path}
            for phases in n03_paths
        ],
    }, indent=2) + "\n",
    encoding="utf-8",
)
bridge_payload = {"apiLevel": api, "mode": mode, "bridge": bridge}
if mode == "native-only":
    bridge_payload["bridgeRestriction"] = (
        "Android API 24/25 stock AOSP WebView 52.0.2743.100 is below Capacitor 8 Bridge minimum "
        "WebView requirement; WebView bridge classes are explicitly excluded and Native suites run in full."
    )
(art / "bridge-report.json").write_text(
    json.dumps(bridge_payload, indent=2) + "\n", encoding="utf-8"
)
(art / "fault-injection-report.json").write_text(
    json.dumps({"apiLevel": api, "faults": faults}, indent=2) + "\n", encoding="utf-8"
)
with (art / "benchmark-raw-samples.jsonl").open("w", encoding="utf-8") as fh:
    for item in raw_samples:
        fh.write(json.dumps(item) + "\n")

agg = {}
for scale in sorted({s["scale"] for s in raw_samples}):
    for route in ("A1", "A2", "C"):
        sub = [s for s in raw_samples if s["scale"] == scale and s.get("route") == route]
        warm = [s for s in sub if not s.get("cold")]
        if not warm:
            continue
        def stats(field):
            vals = [x[field] for x in warm if isinstance(x.get(field), (int, float)) and x[field] >= 0]
            if not vals:
                return None
            return {
                "warmMedian": statistics.median(vals),
                "warmMin": min(vals),
                "warmMax": max(vals),
            }
        agg[f"{scale}_{route}"] = {
            "countAll": len(sub),
            "countWarm": len(warm),
            "totalMs": stats("totalMs"),
            "writeBlockMs": stats("writeBlockMs"),
            "dbReadMs": stats("dbReadMs"),
            "kdfAeadMs": stats("kdfAeadMs"),
            "fsyncReadbackMs": stats("fsyncReadbackMs"),
            "finalBytes": stats("finalBytes"),
            "peakRssKiB": stats("peakRssKiB"),
            "peakNativeHeapBytes": stats("peakNativeHeapBytes"),
            "peakJavaHeapBytes": stats("peakJavaHeapBytes"),
            "logicalVerifiedCount": sum(1 for x in sub if x.get("logicalVerified")),
        }

(art / "benchmark-summary.json").write_text(
    json.dumps({"apiLevel": api, "sampleCount": len(raw_samples), "summaries": bench_summaries, "aggregatedWarm": agg}, indent=2) + "\n",
    encoding="utf-8",
)
PYEOF
  exit "$exit_code"
}
trap collect_ci_artifacts EXIT

# Wait until system_server & package manager are stable after boot
qa_deadline=$((SECONDS + 120))
qa_stable=0
qa_previous_pid=''
while (( SECONDS < qa_deadline )); do
  qa_current_pid=$(timeout 10s adb shell pidof system_server | tr -d '\r' || true)
  qa_package=$(timeout 10s adb shell service check package | tr -d '\r' || true)
  if [[ -n "$qa_current_pid" && "$qa_current_pid" == "$qa_previous_pid" && "$qa_package" == 'Service package: found' ]]; then
    qa_stable=$((qa_stable + 1))
  else
    qa_stable=0
  fi
  if (( qa_stable >= 3 )); then break; fi
  qa_previous_pid=$qa_current_pid
  sleep 5
done
if (( qa_stable < 3 )); then
  echo 'Android framework did not stabilize'
  exit 1
fi

{
  echo "=== DEVICE INFO (API ${API_LEVEL}) ==="
  adb shell getprop ro.build.version.sdk | tr -d '\r' | sed 's/^/ro.build.version.sdk=/'
  adb shell getprop ro.build.version.release | tr -d '\r' | sed 's/^/ro.build.version.release=/'
  adb shell getprop ro.build.fingerprint | tr -d '\r' | sed 's/^/ro.build.fingerprint=/'
  adb shell getprop ro.product.cpu.abilist | tr -d '\r' | sed 's/^/ro.product.cpu.abilist=/'
  echo "=== WEBVIEW ==="
  adb shell dumpsys webviewupdate 2>&1 | tr -d '\r' || true
  adb shell dumpsys package com.google.android.webview 2>&1 | grep -m1 versionName | tr -d '\r' || true
  adb shell dumpsys package com.android.webview 2>&1 | grep -m1 versionName | tr -d '\r' || true
} > "$ARTIFACT_DIR/device-info.txt"

adb logcat -G 16M || true
adb logcat -c || true

if [ "$MODE" = "native-only" ]; then
  # API 24/25 stock WebView 52 is below Capacitor 8 bridge floor; execute full independent Native Crypto / SQLCipher / SAF / Durable Control / Rotation / Compliance suite
  # (including all 5 Native methods of KanataM6Fix02FaultInjectionTest while explicitly excluding WebView Bridge method p1_03).
  TEST_CLASSES="com.yubin.formyself.KanataM6N01CryptoProbeTest,com.yubin.formyself.KanataM6N02SnapshotProbeTest,com.yubin.formyself.KanataM6N04SafLifecycleTest,com.yubin.formyself.KanataM6SchemeCInteropAndNegativeTest,com.yubin.formyself.KanataM6F02FaultMatrixTest,com.yubin.formyself.KanataM6Fix02FaultInjectionTest#p1_01_duplicateTaskIdConcurrencyAndCrossProcessProtection,com.yubin.formyself.KanataM6Fix02FaultInjectionTest#p1_02_importerTargetMutexConcurrencyAndSidecarSafety,com.yubin.formyself.KanataM6Fix02FaultInjectionTest#p1_04_sensitiveBufferLifecycleAndZeroizationAcrossAll8FaultPoints,com.yubin.formyself.KanataM6Fix02FaultInjectionTest#p1_05_durabilityDirFsyncFailureCommitWindowKillAndFsProbe,com.yubin.formyself.KanataM6Fix02FaultInjectionTest#p2_01_journalPathValidationAndUntrustedRejection,com.yubin.formyself.KanataM6Fix03CommitAndLockTest,com.yubin.formyself.KanataM6Fix04StableLockTest,com.yubin.formyself.KanataM603N05DurableTxControlTest,com.yubin.formyself.KanataM604PasswordRotationTest,com.yubin.formyself.KanataM604RotationFaultMatrixTest,com.yubin.formyself.KanataM605ComplianceAndIsolationTest"
else
  TEST_CLASSES="com.yubin.formyself.KanataM6N01CryptoProbeTest,com.yubin.formyself.KanataM6N02SnapshotProbeTest,com.yubin.formyself.KanataM6N03BoundedMemoryTest,com.yubin.formyself.KanataM6N04SafLifecycleTest,com.yubin.formyself.KanataM6SchemeCInteropAndNegativeTest,com.yubin.formyself.KanataM6F02FaultMatrixTest,com.yubin.formyself.KanataM6Fix02FaultInjectionTest,com.yubin.formyself.KanataM6Fix03CommitAndLockTest,com.yubin.formyself.KanataM6Fix04StableLockTest,com.yubin.formyself.KanataM603N05DurableTxControlTest,com.yubin.formyself.KanataM603EndToEndRemediationTest,com.yubin.formyself.KanataM603R2FinalRemediationTest,com.yubin.formyself.KanataM603R3AdmissionBarrierTest,com.yubin.formyself.KanataM603R3BackgroundWriterBarrierTest,com.yubin.formyself.KanataM603R3WebViewWriterBarrierE2ETest,com.yubin.formyself.KanataM603RestoreEngineAndCoordinatorTest,com.yubin.formyself.KanataM603BridgeCapabilityTest,com.yubin.formyself.KanataM603CapacityBenchmarkTest,com.yubin.formyself.KanataM6AcBenchmarkTest,com.yubin.formyself.KanataM604PasswordRotationTest,com.yubin.formyself.KanataM604RotationFaultMatrixTest,com.yubin.formyself.KanataM604WebViewRotationE2ETest,com.yubin.formyself.KanataM605ComplianceAndIsolationTest"
fi

(
  cd android
  bash ./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m \
    -Pkotlin.compiler.execution.strategy=in-process \
    -PkanataM2Synthetic=true -PkanataM6Synthetic=true \
    :app:connectedDebugAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.class=${TEST_CLASSES}"
) 2>&1 | tee "$ARTIFACT_DIR/gradle-connected-test.log"
