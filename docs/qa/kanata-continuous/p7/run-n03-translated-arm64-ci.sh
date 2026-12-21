#!/usr/bin/env bash
set -euo pipefail

# CI-only. Force the ARM64 app ABI on a newly created x86 emulator using native translation.
# Never accept this diagnostic as representative ARM hardware or as a P7 release receipt.
out=n03-translated-arm64
mkdir -p "$out"
printf '%s\n' 'diagnostic-only: x86_64 emulator, ARM64 native translation' > "$out/environment.txt"
[[ $(<probe-handoff/source-sha.txt) == "$GITHUB_SHA" ]]
(cd probe-handoff && sha256sum --strict -c apk-sha256.txt)
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
[[ $(adb shell getprop ro.product.cpu.abi | tr -d '\r') == x86_64 ]]
abis=$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')
bridge=$(adb shell getprop ro.dalvik.vm.native.bridge | tr -d '\r')
if [[ ,$abis, != *,arm64-v8a,* || -z $bridge || $bridge == 0 ]]; then
  echo 'ARM64_TRANSLATION_UNAVAILABLE' | tee "$out/result.txt"
  exit 1
fi
adb install --abi arm64-v8a probe-handoff/app-debug.apk
adb install probe-handoff/app-debug-androidTest.apk
adb shell dumpsys package com.yubin.formyself.m2qa | tr -d '\r' \
  | grep -E '^[[:space:]]*primaryCpuAbi=arm64-v8a$' > "$out/installed-abi.txt"
adb logcat -c
rc=0
timeout 360s adb shell am instrument -w -r \
  -e class 'com.yubin.formyself.KanataM6N03BoundedMemoryTest#probeCursorWindowLongFieldsAndPreAllocRejection' \
  com.yubin.formyself.m2qa.test/androidx.test.runner.AndroidJUnitRunner > "$out/instrumentation.txt" 2>&1 || rc=$?
tr -d '\r' < "$out/instrumentation.txt" > "$out/instrumentation.normalized"
mv "$out/instrumentation.normalized" "$out/instrumentation.txt"
adb logcat -d -v threadtime -s KanataM6N03:I '*:S' > "$out/.transient-log"
python3 - "$out" <<'PY'
import re, sys
from pathlib import Path

out = Path(sys.argv[1])
log = out / '.transient-log'
pattern = re.compile(r'^\d\d-\d\d\s+\S+\s+(\d+)\s+\d+\s+I\s+KanataM6N03\s*:\s*N03_PHASE=([A-Z_]+)$')
expected = 'IMPORT_BEGIN IMPORT_INPUT_OPENED IMPORT_INITIAL_INPUT_READ IMPORT_HEADER_ACCEPTED IMPORT_ENVELOPE_OPEN_BEGIN IMPORT_ENVELOPE_OPEN_RETURNED IMPORT_ENVELOPE_ACCEPTED IMPORT_MANIFEST_ACCEPTED IMPORT_ROWS_DB_OPEN_BEGIN IMPORT_ROWS_DB_OPEN_DONE IMPORT_ROWS_SCHEMA_READY IMPORT_STAGE_TRANSACTION_BEGAN IMPORT_STAGE_TRANSACTION_COMMITTED IMPORT_DONE TARGET_READBACK_BEGIN TARGET_READBACK_DONE'.split()
active, attempts = {}, []
for line in log.read_text(errors='replace').splitlines():
    match = pattern.fullmatch(line)
    if not match:
        continue
    pid, phase = match.groups()
    if phase == expected[0]:
        active[pid] = []
        attempts.append(active[pid])
    if phase in expected and pid in active:
        active[pid].append(phase)
log.unlink()
(out / 'ordered-phases.txt').write_text('\n'.join(' '.join(a) for a in attempts) + '\n')
if len(attempts) != 1 or attempts[0] != expected:
    sys.exit('N03_NO_COMPLETE_ORDERED_IMPORT_READBACK')
PY
[[ $rc == 0 ]]
grep -Fxq 'INSTRUMENTATION_STATUS: test=probeCursorWindowLongFieldsAndPreAllocRejection' "$out/instrumentation.txt"
grep -Fxq 'INSTRUMENTATION_STATUS_CODE: 0' "$out/instrumentation.txt"
grep -Fxq 'OK (1 test)' "$out/instrumentation.txt"
printf '%s\n' 'ARM64_TRANSLATED_READBACK_PASSED (not representative ARM evidence)' | tee "$out/result.txt"
