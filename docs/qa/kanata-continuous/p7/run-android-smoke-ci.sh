#!/usr/bin/env bash
set -euo pipefail

# This driver is only for an ephemeral GitHub-hosted runner; it never modifies
# a previously installed package, and cannot consume fixture data from a user.
[[ ${GITHUB_ACTIONS:-} == true && ${GITHUB_REF:-} == refs/heads/Kanata &&
   ${RUNNER_ENVIRONMENT:-} == github-hosted ]]

[[ $# -eq 0 || ($# -eq 1 && (${1:-} == --read-query-100k || ${1:-} == --saf-output || ${1:-} == --saf-create-restore || ${1:-} == --saf-stock-open-restore || ${1:-} == --saf-stock-open-action || ${1:-} == --saf-open-cancel || ${1:-} == --native-rotation-abort || ${1:-} == --native-rotation-gate-restart || ${1:-} == --native-rotation-gate || ${1:-} == --native-reauth)) ]]
mode=${1:-}
package=com.yubin.formyself.p7qa
app=android/app/build/outputs/apk/debug/app-debug.apk
test_apk=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
aapt="${ANDROID_HOME:?}/build-tools/35.0.0/aapt"
art=p7-smoke-artifacts
mkdir -p -- "$art"

"$aapt" dump badging "$app" | grep -E "^package: name='$package'" > "$art/app-package.txt"
[[ $(sed -n "s/^package: name='\([^']*\)'.*/\1/p" "$art/app-package.txt") == "$package" ]]
"$aapt" dump badging "$test_apk" > "$art/test-package.txt"
grep -F "package: name='$package.test'" "$art/test-package.txt"
"$aapt" dump xmltree "$test_apk" AndroidManifest.xml > "$art/test-manifest.txt"
grep -Eq 'A: android:targetPackage[^=]*="com\.yubin\.formyself\.p7qa"([[:space:]]|$)' "$art/test-manifest.txt"
grep -Eq 'A: android:name[^=]*="androidx\.test\.runner\.AndroidJUnitRunner"([[:space:]]|$)' "$art/test-manifest.txt"
# The provider and writable QA seam are instrumentation-only, never in the app APK.
grep -Fq 'com.yubin.formyself.p7qa.test.p7output' "$art/test-manifest.txt"
"$aapt" dump xmltree "$app" AndroidManifest.xml > "$art/app-manifest.txt"
if grep -Fq 'com.yubin.formyself.p7qa.test.p7output' "$art/app-manifest.txt"; then
  echo 'Synthetic output provider must not appear in the app APK.' >&2
  exit 1
fi

# Reference fixture and implementation must be visible only in the instrumentation APK.
python3 - "$app" "$test_apk" <<'PY'
from sys import argv
from zipfile import ZipFile

reference = b"Lcom/yubin/formyself/KanataM6StagingRestoreEngine;"
fixture = "assets/node_interop_populated.kpb1"
def has_reader(apk):
    return any(reference in apk.read(name) for name in apk.namelist()
               if name.startswith("classes") and name.endswith(".dex"))
with ZipFile(argv[1]) as app, ZipFile(argv[2]) as tests:
    if fixture in app.namelist() or has_reader(app):
        raise SystemExit("Reference staging leaked into the app APK.")
    if fixture not in tests.namelist() or not has_reader(tests):
        raise SystemExit("Reference staging missing from the test APK.")
PY

# Before any credential enters the bridge, verify the actual packaged config.
# This does not register or approve the P7 credential-proof transport.
python3 docs/qa/kanata-continuous/p7/verify-silent-capacitor-config.py "$app"

devices=$(adb devices)
mapfile -t attached < <(awk 'NR > 1 && NF > 0 {print $1 ":" $2}' <<< "$devices")
[[ ${#attached[@]} -eq 1 && ${attached[0]} =~ ^emulator-[0-9]+:device$ ]]
serial=${attached[0]%:device}
[[ $(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r') == 34 ]]
[[ $(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
for candidate in "$package" "$package.test"; do
  listing=$(adb -s "$serial" shell pm list packages "$candidate")
  if grep -Fxq "package:$candidate" <<< "${listing//$'\r'/}"; then
    echo 'Unexpected existing P7 package; refusing to install.' >&2
    exit 1
  fi
done

sha256sum "$app" "$test_apk" > "$art/apk-sha256.txt"
git rev-parse HEAD > "$art/source-sha.txt"
adb -s "$serial" install "$app"
adb -s "$serial" install -t "$test_apk"

collect_first_install_refusals() {
  # The isolated native plugin already emits these fixed codes. Drop everything else.
  adb -s "$serial" logcat -d -v raw -s KanataP7Install:W '*:S' 2>/dev/null \
    | grep -E '^P7_(FIRST_INSTALL_(INACTIVE|BUSY|NOT_FRESH|BAD_CHALLENGE|REVOKED)|NONCE_INVALID|NATIVE_BOOTSTRAP_FAILED)
  local class=$1 expected=$2 output="$art/$1.txt"
  timeout 420 adb -s "$serial" shell am instrument -w -r -e class "com.yubin.formyself.$class" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$output" || return 1
  grep -Fxq 'INSTRUMENTATION_CODE: -1' "$output" || return 1
  grep -Eq "^OK \($expected tests?\)$" "$output" || return 1
  ! grep -Eq '^INSTRUMENTATION_STATUS_CODE: -|^INSTRUMENTATION_(FAILED|ABORTED):|^FAILURES!!!' "$output"
}

if [[ "$mode" == --saf-stock-open-restore ]]; then
  run_instrumentation 'KanataP7SyntheticSafStockOpenActionTest#restoresReferenceBackupThroughStockOpenAndReopens' 1
elif [[ "$mode" == --saf-stock-open-action ]]; then
  run_instrumentation 'KanataP7SyntheticSafStockOpenActionTest#opensStockFixtureWithOneAccessibilityAction' 1
elif [[ "$mode" == --saf-open-cancel ]]; then
  run_instrumentation 'KanataP7SyntheticSafOpenCancelTest#stockOpenBackReturnsCancellationWithoutSelection' 1
elif [[ "$mode" == --saf-create-restore ]]; then
  run_instrumentation 'KanataP7SyntheticSafDocumentsUiTest#writesOnceThroughRealDocumentsUiAndVerifiesSameUri' 1
elif [[ "$mode" == --saf-output ]]; then
  run_instrumentation KanataP7CapacityFsSamplerTest 1
  run_instrumentation KanataP7SyntheticSafHandoffTest 11
  run_instrumentation KanataP7SyntheticSafOutputTest 2
  run_instrumentation KanataP7SyntheticSafDocumentsUiTest#writesOnceThroughRealDocumentsUiAndVerifiesSameUri 1
  # These diagnostics use distinct activities/fixtures. Record both outcomes even
  # if the first fails, but do not turn either failure into a green lane.
  diagnostic_failed=0
  run_instrumentation KanataP7SyntheticSafDocumentsUiTest#opensExactReadOnlyPublicHeaderAndRefusesActivation 1 || diagnostic_failed=1
  run_instrumentation KanataP7SyntheticSafDocumentsUiTest#opensExactBuiltInDownloadsFixtureOnce 1 || diagnostic_failed=1
  exit "$diagnostic_failed"
elif [[ "$mode" == --native-rotation-gate-restart || "$mode" == --native-rotation-abort ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#publishesGateAndRecordsColdStartCheckpoint' 1
  # Stop only the exact isolated package on this ephemeral emulator; preserve its storage.
  adb -s "$serial" shell am force-stop "$package"
  status=0
  pids=$(adb -s "$serial" shell pidof "$package") || status=$?
  [[ $status == 1 && -z "$pids" ]]
  if [[ "$mode" == --native-rotation-abort ]]; then
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessDecidesPreviousOnlyWithOldPassword' 1
    adb -s "$serial" shell am force-stop "$package"
    status=0
    pids=$(adb -s "$serial" shell pidof "$package") || status=$?
    [[ $status == 1 && -z "$pids" ]]
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessPreservesDecidedPreviousUntilReplay' 1
  else
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessBlocksOrdinaryWritersAtSameGate' 1
  fi
elif [[ "$mode" == --native-rotation-gate ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#nativeProofAndDrainPublishOnlyDurableRotationGate' 1
  adb -s "$serial" uninstall "$package"
  adb -s "$serial" install "$app"
  run_instrumentation 'KanataP7CapacityOpenUiTest#stoppingLiveHostBeforeGateKeepsAuthoritativeReady' 1
elif [[ "$mode" == --native-reauth ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#observesLiveCapacityAndVerifiesSnapshotDuringSend' 1
  # Each drain permanently fences its isolated process. Only the exact p7qa app on
  # the checked emulator was installed above; never touch another app or device.
  for test in drainsBothLiveWriterGatesOnlyAfterReauthentication stoppingActivityDuringDrainRefusesCompletionWithoutChangingReady; do
    adb -s "$serial" uninstall "$package"
    adb -s "$serial" install "$app"
    run_instrumentation "KanataP7CapacityOpenUiTest#$test" 1
  done
elif [[ "$mode" == --read-query-100k ]]; then
  timeout 510 node docs/qa/kanata-continuous/p7/verify-p7-ui-smoke-ci.mjs "$serial" "$mode"
else
  # Verify the real native Preferences slot before any synthetic account initializes.
  run_instrumentation KanataP7PersistedAuthOnDeviceTest 1
  run_instrumentation KanataP7PersistedAuthProbeTest 1
  run_instrumentation KanataP7AuthoritativeBootstrapTest 2
  run_instrumentation KanataP7FirstGenerationStageTest 1
  run_instrumentation KanataP7StagedNativeRewrapTest 3
  run_instrumentation KanataP7ActiveEnvelopeProofTest 7
  run_instrumentation KanataP7CredentialBridgeAssemblyTest 15
  run_instrumentation KanataP7NativeCredentialPromptTest 3
  run_instrumentation KanataP7ConnectionOwnerPinTest 4
  run_instrumentation KanataP7StagedRowStatementTest 2
  run_instrumentation KanataP7AuthenticatedReferenceStagingTest 3
  timeout 420 node docs/qa/kanata-continuous/p7/verify-p7-ui-smoke-ci.mjs "$serial"
fi
 \
    | sort | uniq -c | tee "$art/first-install-refusals.txt" || true
}
trap 'status=$?; if [[ $status -ne 0 ]]; then collect_first_install_refusals; fi' EXIT

run_instrumentation() {
  local class=$1 expected=$2 output="$art/$1.txt"
  timeout 420 adb -s "$serial" shell am instrument -w -r -e class "com.yubin.formyself.$class" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$output" || return 1
  grep -Fxq 'INSTRUMENTATION_CODE: -1' "$output" || return 1
  grep -Eq "^OK \($expected tests?\)$" "$output" || return 1
  ! grep -Eq '^INSTRUMENTATION_STATUS_CODE: -|^INSTRUMENTATION_(FAILED|ABORTED):|^FAILURES!!!' "$output"
}

if [[ "$mode" == --saf-stock-open-restore ]]; then
  run_instrumentation 'KanataP7SyntheticSafStockOpenActionTest#restoresReferenceBackupThroughStockOpenAndReopens' 1
elif [[ "$mode" == --saf-stock-open-action ]]; then
  run_instrumentation 'KanataP7SyntheticSafStockOpenActionTest#opensStockFixtureWithOneAccessibilityAction' 1
elif [[ "$mode" == --saf-open-cancel ]]; then
  run_instrumentation 'KanataP7SyntheticSafOpenCancelTest#stockOpenBackReturnsCancellationWithoutSelection' 1
elif [[ "$mode" == --saf-create-restore ]]; then
  run_instrumentation 'KanataP7SyntheticSafDocumentsUiTest#writesOnceThroughRealDocumentsUiAndVerifiesSameUri' 1
elif [[ "$mode" == --saf-output ]]; then
  run_instrumentation KanataP7CapacityFsSamplerTest 1
  run_instrumentation KanataP7SyntheticSafHandoffTest 11
  run_instrumentation KanataP7SyntheticSafOutputTest 2
  run_instrumentation KanataP7SyntheticSafDocumentsUiTest#writesOnceThroughRealDocumentsUiAndVerifiesSameUri 1
  # These diagnostics use distinct activities/fixtures. Record both outcomes even
  # if the first fails, but do not turn either failure into a green lane.
  diagnostic_failed=0
  run_instrumentation KanataP7SyntheticSafDocumentsUiTest#opensExactReadOnlyPublicHeaderAndRefusesActivation 1 || diagnostic_failed=1
  run_instrumentation KanataP7SyntheticSafDocumentsUiTest#opensExactBuiltInDownloadsFixtureOnce 1 || diagnostic_failed=1
  exit "$diagnostic_failed"
elif [[ "$mode" == --native-rotation-gate-restart || "$mode" == --native-rotation-abort ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#publishesGateAndRecordsColdStartCheckpoint' 1
  # Stop only the exact isolated package on this ephemeral emulator; preserve its storage.
  adb -s "$serial" shell am force-stop "$package"
  status=0
  pids=$(adb -s "$serial" shell pidof "$package") || status=$?
  [[ $status == 1 && -z "$pids" ]]
  if [[ "$mode" == --native-rotation-abort ]]; then
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessDecidesPreviousOnlyWithOldPassword' 1
    adb -s "$serial" shell am force-stop "$package"
    status=0
    pids=$(adb -s "$serial" shell pidof "$package") || status=$?
    [[ $status == 1 && -z "$pids" ]]
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessPreservesDecidedPreviousUntilReplay' 1
  else
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessBlocksOrdinaryWritersAtSameGate' 1
  fi
elif [[ "$mode" == --native-rotation-gate ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#nativeProofAndDrainPublishOnlyDurableRotationGate' 1
  adb -s "$serial" uninstall "$package"
  adb -s "$serial" install "$app"
  run_instrumentation 'KanataP7CapacityOpenUiTest#stoppingLiveHostBeforeGateKeepsAuthoritativeReady' 1
elif [[ "$mode" == --native-reauth ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#observesLiveCapacityAndVerifiesSnapshotDuringSend' 1
  # Each drain permanently fences its isolated process. Only the exact p7qa app on
  # the checked emulator was installed above; never touch another app or device.
  for test in drainsBothLiveWriterGatesOnlyAfterReauthentication stoppingActivityDuringDrainRefusesCompletionWithoutChangingReady; do
    adb -s "$serial" uninstall "$package"
    adb -s "$serial" install "$app"
    run_instrumentation "KanataP7CapacityOpenUiTest#$test" 1
  done
elif [[ "$mode" == --read-query-100k ]]; then
  timeout 510 node docs/qa/kanata-continuous/p7/verify-p7-ui-smoke-ci.mjs "$serial" "$mode"
else
  # Verify the real native Preferences slot before any synthetic account initializes.
  run_instrumentation KanataP7PersistedAuthOnDeviceTest 1
  run_instrumentation KanataP7PersistedAuthProbeTest 1
  run_instrumentation KanataP7AuthoritativeBootstrapTest 2
  run_instrumentation KanataP7FirstGenerationStageTest 1
  run_instrumentation KanataP7StagedNativeRewrapTest 3
  run_instrumentation KanataP7ActiveEnvelopeProofTest 7
  run_instrumentation KanataP7CredentialBridgeAssemblyTest 15
  run_instrumentation KanataP7NativeCredentialPromptTest 3
  run_instrumentation KanataP7ConnectionOwnerPinTest 4
  run_instrumentation KanataP7StagedRowStatementTest 2
  run_instrumentation KanataP7AuthenticatedReferenceStagingTest 3
  timeout 420 node docs/qa/kanata-continuous/p7/verify-p7-ui-smoke-ci.mjs "$serial"
fi
