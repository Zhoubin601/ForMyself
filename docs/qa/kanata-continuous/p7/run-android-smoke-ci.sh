#!/usr/bin/env bash
set -euo pipefail

# This driver is only for an ephemeral GitHub-hosted runner; it never modifies
# a previously installed package, and cannot consume fixture data from a user.
[[ ${GITHUB_ACTIONS:-} == true && ${GITHUB_REF:-} == refs/heads/Kanata &&
   ${RUNNER_ENVIRONMENT:-} == github-hosted ]]

[[ $# -eq 0 || ($# -eq 1 && (${1:-} == --read-query-100k || ${1:-} == --saf-output || ${1:-} == --saf-create-restore || ${1:-} == --saf-stock-open-restore || ${1:-} == --saf-stock-open-action || ${1:-} == --saf-open-cancel || ${1:-} == --native-rotation-abort || ${1:-} == --native-rotation-gate-restart || ${1:-} == --native-rotation-target || ${1:-} == --native-rotation-gate || ${1:-} == --native-first-run-absent || ${1:-} == --native-settings-rotation || ${1:-} == --native-fresh-enrollment || ${1:-} == --native-credential-successor || ${1:-} == --native-reauth)) ]]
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
if [[ ${KANATA_P7_AOSP_COMPARISON:-0} == 1 ]]; then
  [[ "$mode" == --native-rotation-target || "$mode" == --native-rotation-gate-restart ]]
  [[ $(adb -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r') == x86_64 ]]
  packages=$(adb -s "$serial" shell pm list packages | tr -d '\r')
  [[ -n "$packages" ]]
  if grep -Fxq 'package:com.google.android.gms' <<< "$packages"; then exit 1; fi
  webview=$(adb -s "$serial" shell dumpsys webviewupdate | tr -d '\r')
  grep -Eq 'Current WebView package \(name, version\): \(com\.android\.webview,' <<< "$webview"
  echo 'P7_AOSP_COMPARATOR_API34_X86_64_WEBVIEW_WITHOUT_GMS' | tee "$art/aosp-comparison.txt"
fi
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
  # Only fixed codes already emitted by the isolated native plugin.
  adb -s "$serial" logcat -d -v raw -s KanataP7Install:W '*:S' 2>/dev/null \
    | grep -E '^P7_(FIRST_INSTALL_(INACTIVE|BUSY|NOT_FRESH|BAD_CHALLENGE|REVOKED)|NONCE_INVALID|NATIVE_BOOTSTRAP_FAILED|FIRST_INSTALL_STABLE_LOCK_HEAD_LAST|BOOTSTRAP_(BEGIN_ELIGIBLE|COMMIT_ENTERED|COMMIT_PRE_STAGE_CHECK|COMMIT_PRE_PUBLISH_CHECK|COMMIT_HEAD_VERIFIED|FIXTURE_AFTER_AUTH|FIXTURE_NOT_ARMED|FIXTURE_AUTH_NOT_READY|IDENTITY_REJECTED|STAGE_REJECTED|PREHEAD_NOT_FENCED|NOT_FINALIZED|LOCK_CHANGED)|BOOTSTRAP_ELIGIBILITY_VERIFIED|BOOTSTRAP_PREFS_REMAINED_BUSY|BOOTSTRAP_(OLD_STORAGE_PRESENT|PREFS_BACKUP_PRESENT|INVENTORY_UNVERIFIED|ROTATION_PENDING|ROOT_EXISTS|STATE_UNKNOWN|STATUS_UNVERIFIED))$' \
    > "$art/first-install-stages.txt" || true
  sort "$art/first-install-stages.txt" | uniq -c | tee "$art/first-install-refusals.txt" || true
}
collect_cold_replay_diagnostic() {
  case "$mode" in
    --native-rotation-abort|--native-rotation-target|--native-rotation-gate-restart) ;;
    *) return 0 ;;
  esac
  adb -s "$serial" logcat -d -v raw -s KanataP7ReplayProbe:I '*:S' 2>/dev/null \
    | grep -E '^(COLD_ENTER|HEAD|AUTH|CREDENTIAL_BINDING|VAULT|NATIVE_FENCES|DATABASE_RECEIPT|DATABASE_RECEIPT_VERIFIED|UI_LAUNCH|UI_FENCES|FINALIZE_PREVIOUS|CLEANUP_PENDING_FENCED|NATIVE_CLEANUP|NATIVE_CLEANUP_FENCED|COLD_CREDENTIAL_CLEANUP|CREDENTIAL_CLEANUP_READY_FENCED|COLD_ORDINARY_WRITE|COLD_ORDINARY_READBACK|ORDINARY_WRITE_VERIFIED|ORDINARY_READBACK_VERIFIED|GATE_RESTART_ENTER|GATE_RESTART_HOST_STARTED|GATE_RESTART_DURABLE_FENCES_CHECKED|UNPUBLISHED_CAPABILITY_ISSUED|UNPUBLISHED_STALE_REFUSED|UNPUBLISHED_SUMMARY_SEALED|UNPUBLISHED_SUMMARY_MATCHED|UNPUBLISHED_SUMMARY_PRESERVED_GATE|UNPUBLISHED_CREDENTIAL_CANDIDATE_PRESERVED_GATE|COPY|ENVELOPE|JNI_LOAD|OPEN|INTEGRITY|READ|CLOSE)$' \
    | tee "$art/rotation-replay-stages.txt" || true
  collect_crash_kind REPLAY rotation-replay
}
collect_crash_kind() {
  # Do not retain the crash buffer itself, paths, messages, or app data.
  local dump label=$1
  dump=$(adb -s "$serial" logcat -d -b crash -v raw 2>/dev/null) || return 0
  {
    if grep -q 'Fatal signal 11' <<< "$dump"; then echo "P7_${label}_SIGSEGV"; fi
    if grep -q 'Fatal signal 6' <<< "$dump"; then echo "P7_${label}_SIGABRT"; fi
    if grep -q 'UnsatisfiedLinkError' <<< "$dump"; then echo "P7_${label}_JNI_LINK"; fi
    if grep -Eq 'NoSuchMethodError|NoClassDefFoundError' <<< "$dump"; then echo "P7_${label}_RUNTIME_LINK"; fi
    if grep -q 'SQLite' <<< "$dump"; then echo "P7_${label}_SQLITE_FRAME"; fi
    if grep -q 'FATAL EXCEPTION' <<< "$dump"; then echo "P7_${label}_JAVA_FATAL"; fi
  } | tee "$art/$2-crash-kind.txt"
}
collect_authority_probe_diagnostic() {
  # Only fixed QA policy reasons; never emit exception text or app records.
  adb -s "$serial" logcat -d -v raw -s KanataP7AuthorityProbe:I '*:S' 2>/dev/null \
    | grep -E '^(READY|IN_MEMORY_FENCE|AUTHORITY_OBSERVATION_FAILED|INVENTORY_LEGACY_PRESENT|INVENTORY_ROTATION_PENDING|INVENTORY_PREFERENCES_BACKUP_PRESENT|INVENTORY_UNVERIFIED|P7_IDENTITY_INVALID|LEGACY_OR_RECOVERY_PRESENT|TX_CONTROL_BLOCKED|TX_CONTROL_UNINITIALIZED|RECOVERY_ACTION_NOT_READY|HEAD_NOT_FINALIZED|ROTATION_CLEANUP_PENDING|EMPTY_OR_INVALID_GENERATION|ACTIVE_GENERATION_MISMATCH|GENERATION_ROUTE_UNVERIFIED)$' \
    | tail -24 | tee "$art/authority-probe-decisions.txt" || true
}
collect_detached_fresh_diagnostic() {
  [[ "$mode" == --native-fresh-enrollment || "$mode" == --native-credential-successor ]] || return 0
  adb -s "$serial" logcat -d -v raw -s KanataP7FreshProof:I '*:S' 2>/dev/null \
    | grep -E '^DETACHED_(STAGE_SEALED|GENESIS_INSTALLED|AUTH_HEAD_CAPTURED|AUTH_VERIFIED|REOPEN_ADMITTED|SQLITE_READ_OK|PIN_RECHECK_OK)$' \
    | tail -30 | tee "$art/detached-native-auth-stages.txt" || true
  collect_crash_kind DETACHED detached-native-auth
}
trap 'status=$?; if [[ $status -ne 0 || "$mode" == --native-reauth ]]; then collect_first_install_refusals; fi; if [[ $status -ne 0 ]]; then collect_authority_probe_diagnostic; collect_cold_replay_diagnostic; collect_detached_fresh_diagnostic; fi' EXIT

run_instrumentation() {
  local class=$1 expected=$2 output="$art/$1.txt"
  shift 2
  timeout 420 adb -s "$serial" shell am instrument -w -r -e class "com.yubin.formyself.$class" \
    "$@" "$package.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$output" || return 1
  grep -Fxq 'INSTRUMENTATION_CODE: -1' "$output" || return 1
  grep -Eq "^OK \($expected tests?\)$" "$output" || return 1
  ! grep -Eq '^INSTRUMENTATION_STATUS_CODE: -|^INSTRUMENTATION_(FAILED|ABORTED):|^FAILURES!!!' "$output"
}

# Keep only an exact same-package/PID, bounded exit category; never the raw dump.
run_with_exit_category() {
  local name=$1 label=$2
  shift 2
  local fresh_start fresh_host_start fresh_host_stop fresh_stop fresh_pid
  fresh_start=$(adb -s "$serial" shell date "'+%Y-%m-%d %H:%M:%S.%3N %z'" | tr -d '\r') || fresh_start=
  fresh_host_start=$(date +%s%3N)
  if ! run_instrumentation "$name" 1 "$@"; then
    # A normal assertion failure may itself cause a runner shutdown. Do not
    # label that teardown as a crash; classify only a reported process exit.
    grep -Eq '^INSTRUMENTATION_RESULT: shortMsg=Process crashed\.$' "$art/$name.txt" || return 1
    fresh_host_stop=$(date +%s%3N)
    fresh_stop=$(adb -s "$serial" shell date "'+%Y-%m-%d %H:%M:%S.%3N %z'" | tr -d '\r') || fresh_stop=
    fresh_pid=$(sed -nE 's/^INSTRUMENTATION_STATUS: p7_exit_probe_pid=([1-9][0-9]*)$/\1/p' "$art/$name.txt")
    adb -s "$serial" shell dumpsys activity exit-info "$package" 2>/dev/null \
      | node --input-type=module -e '
        import { readFileSync } from "node:fs";
        import { classifyP7ExitInfo } from "./docs/qa/kanata-continuous/p7/p7-ui-exit-info.mjs";
        const [pid, start, stop, elapsed, label] = process.argv.slice(1);
        console.log("P7_" + label + "_EXIT_" + classifyP7ExitInfo(readFileSync(0, "utf8"),
          pid, start, stop, Number(elapsed)));
      ' "$fresh_pid" "$fresh_start" "$fresh_stop" "$((fresh_host_stop - fresh_host_start))" "$label" \
      | tee "$art/$label-exit-category.txt" || true
    return 1
  fi
}

# Called only after the ephemeral emulator and exact isolated package checks above.
# ADB transport failure is not evidence of process exit. Require a remote sentinel
# and a successful call, with a bounded observation window and no test replay.
require_isolated_process_exit() {
  local proof attempt
  timeout 8 adb -s "$serial" shell am force-stop "$package" || {
    echo 'P7_ISOLATED_FORCE_STOP_FAILED' >&2
    return 1
  }
  for ((attempt=0; attempt<12; attempt++)); do
    if proof=$(timeout 2 adb -s "$serial" shell \
        'pidof com.yubin.formyself.p7qa >/dev/null; test $? -eq 1 && printf "%s" P7_PROCESS_ABSENT') &&
        [[ "$proof" == P7_PROCESS_ABSENT ]]; then
      return 0
    fi
    sleep 0.25
  done
  echo 'P7_ISOLATED_PROCESS_EXIT_UNCONFIRMED' >&2
  return 1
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
elif [[ "$mode" == --native-rotation-target ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#publishesGateAndRecordsColdStartCheckpoint' 1
  require_isolated_process_exit
  run_with_exit_category 'KanataP7CapacityOpenUiTest#freshProcessBlocksOrdinaryWritersAtSameGate' TARGET_ROTATION_GATE
  require_isolated_process_exit
  run_instrumentation 'KanataP7CapacityOpenUiTest#coldPreparedSelectsTargetButLeavesCredentialsAndWritersUnchanged' 1
  require_isolated_process_exit
  run_instrumentation 'KanataP7CapacityOpenUiTest#coldDecidedTargetPromotesExactCredentialsWithoutOpeningWriters' 1
  require_isolated_process_exit
  run_instrumentation 'KanataP7CapacityOpenUiTest#coldPromotedTargetVerifiesNewStoreAndFinalizesPending' 1
  require_isolated_process_exit
  run_instrumentation 'KanataP7CapacityOpenUiTest#coldFinalizedTargetRetiresPreviousAndKeepsWritersClosed' 1
  require_isolated_process_exit
  run_instrumentation 'KanataP7CapacityOpenUiTest#coldTargetConfirmsInstalledCredentialsWithoutReopeningWriters' 1
  require_isolated_process_exit
  run_instrumentation 'KanataP7CapacityOpenUiTest#coldReadyTargetAcceptsOrdinaryWrite' 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=TARGET_ORDINARY_WRITE_VERIFIED' \
    "$art/KanataP7CapacityOpenUiTest#coldReadyTargetAcceptsOrdinaryWrite.txt"
  require_isolated_process_exit
  run_instrumentation 'KanataP7CapacityOpenUiTest#independentlyReopenedTargetReadsOrdinaryWrite' 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=TARGET_ORDINARY_READBACK_VERIFIED' \
    "$art/KanataP7CapacityOpenUiTest#independentlyReopenedTargetReadsOrdinaryWrite.txt"
elif [[ "$mode" == --native-rotation-gate-restart || "$mode" == --native-rotation-abort ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#publishesGateAndRecordsColdStartCheckpoint' 1
  # Stop only the exact isolated package on this ephemeral emulator; preserve its storage.
  require_isolated_process_exit
  if [[ "$mode" == --native-rotation-abort ]]; then
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessDecidesPreviousOnlyWithOldPassword' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessPreservesDecidedPreviousUntilReplay' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#freshProcessCompletesVerifiedPreviousCleanupWithoutOpeningWriters' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#coldReadyPreviousAcceptsOrdinaryWrite' 1
    grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=ORDINARY_WRITE_VERIFIED' \
      "$art/KanataP7CapacityOpenUiTest#coldReadyPreviousAcceptsOrdinaryWrite.txt"
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#independentlyReopenedPreviousReadsOrdinaryWrite' 1
    grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=ORDINARY_READBACK_VERIFIED' \
      "$art/KanataP7CapacityOpenUiTest#independentlyReopenedPreviousReadsOrdinaryWrite.txt"
  else
    run_with_exit_category 'KanataP7CapacityOpenUiTest#freshProcessBlocksOrdinaryWritersAtSameGate' ROTATION_GATE
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#coldPreparedAcceptsOnlyOldCredentialAndDecidesPrevious' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#coldPreparedPreviousReplaysOriginalAndRecordsVerification' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#coldPreparedPreviousFinalizesWithCleanupStillPending' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#coldPreparedPreviousRetiresOnlyTargetAndKeepsCredentialFences' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#coldPreparedPreviousConfirmsRetainedCredentialsWithoutOpeningWriters' 1
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#coldReadyPreviousAcceptsOrdinaryWrite' 1
    grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=ORDINARY_WRITE_VERIFIED' \
      "$art/KanataP7CapacityOpenUiTest#coldReadyPreviousAcceptsOrdinaryWrite.txt"
    require_isolated_process_exit
    run_instrumentation 'KanataP7CapacityOpenUiTest#independentlyReopenedPreviousReadsOrdinaryWrite' 1
    grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=ORDINARY_READBACK_VERIFIED' \
      "$art/KanataP7CapacityOpenUiTest#independentlyReopenedPreviousReadsOrdinaryWrite.txt"
  fi
elif [[ "$mode" == --native-rotation-gate ]]; then
  run_instrumentation 'KanataP7CapacityOpenUiTest#nativeProofAndDrainPublishOnlyDurableRotationGate' 1
  adb -s "$serial" uninstall "$package"
  adb -s "$serial" install "$app"
  run_instrumentation 'KanataP7CapacityOpenUiTest#stoppingLiveHostBeforeGateKeepsAuthoritativeReady' 1
elif [[ "$mode" == --native-first-run-absent ]]; then
  name='KanataP7CapacityOpenUiTest#nativeFirstRunRotationPreservesAbsentVaultThroughPromotion'
  run_instrumentation "$name" 1
  grep -Eq '^INSTRUMENTATION_STATUS: p7_replay_stage=SETTINGS_ROTATION_FIRST_UNLOCK_VAULT_(CATEGORY_DEFAULT_ONLY|PAIRED_DEFAULTS|RECORD_DEFAULT_ONLY|NEITHER)$' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=SETTINGS_ROTATION_FIRST_RUN_VAULT_ABSENCE_PRESERVED' "$art/$name.txt"
elif [[ "$mode" == --native-fresh-enrollment ]]; then
  name='KanataP7NativeFreshEnrollmentUiTest#createsAndReopensSameDetachedAuthenticatedEnrollment'
  run_instrumentation "$name" 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_FRESH_AUTH_DETACHED_READY_READBACK' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_FRESH_AUTH_MISSING_REVISION_BLOCKED' "$art/$name.txt"
  cp "$art/$name.txt" "$art/native-fresh-enrollment-missing-auth-control.txt"
  # Each instrumentation invocation owns a new process. In particular, do not
  # start the second enrollment while the negative control's runner is exiting.
  stop_detached_test_process() {
    local status pids
    adb -s "$serial" shell am force-stop "$package" || return 1
    status=0
    pids=$(adb -s "$serial" shell pidof "$package") || status=$?
    [[ $status == 1 && -z "$pids" ]]
  }
  stop_detached_test_process
  # Use another enrollment, not the negative-test fixture above.
  lane=$(tr -d '-' </proc/sys/kernel/random/uuid)
  [[ "$lane" =~ ^[a-f0-9]{32}$ ]]
  run_with_exit_category "$name" DETACHED -e p7FreshColdLane "$lane"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_FRESH_AUTH_WAITING_COLD_PROCESS' "$art/$name.txt"
  stop_detached_test_process
  name='KanataP7NativeFreshEnrollmentUiTest#reauthenticatesSameDetachedEnrollmentInNewProcess'
  # Isolate this evidence from the genesis runs in the same emulator.
  adb -s "$serial" logcat -c
  run_instrumentation "$name" 1 -e p7FreshColdLane "$lane"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_FRESH_COLD_OWNER_REVOKED_REFUSED' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_FRESH_COLD_DIALOG_READ_ONLY_VERIFIED' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_FRESH_AUTH_COLD_PROCESS_PINNED_READBACK' "$art/$name.txt"
  adb -s "$serial" logcat -d -v raw -s KanataP7FreshProof:I '*:S' \
    | grep -Fx 'DETACHED_DATASET_ROW_BOUND_TO_HEAD' | tee "$art/native-cold-dataset-row-bound.txt"
elif [[ "$mode" == --native-credential-successor ]]; then
  # Run the successor proof on a new emulator, independent of the three-round fresh-enrollment job.
  name='KanataP7NativeFreshEnrollmentUiTest#createsAndReopensSameDetachedAuthenticatedEnrollment'
  run_with_exit_category "$name" DETACHED_SUCCESSOR -e p7CredentialSuccessor true
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_QA_CREDENTIAL_SUCCESSOR_READBACK' "$art/$name.txt"
  cp "$art/$name.txt" "$art/native-credential-successor-proof.txt"
elif [[ "$mode" == --native-settings-rotation ]]; then
  name='KanataP7CapacityOpenUiTest#freshEligibilityRereadsTransientPreferencesButPreservesPersistentBackup'
  run_instrumentation "$name" 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=FIRST_INSTALL_PREFS_RECHECK_TRANSIENT_AND_PERSISTENT_VERIFIED' "$art/$name.txt"
  adb -s "$serial" uninstall "$package"
  adb -s "$serial" install "$app"
  name='KanataP7CapacityOpenUiTest#nativeSettingsDialogRunsDurableRotationFixture'
  run_instrumentation "$name" 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=SETTINGS_ROTATION_NATIVE_DIALOG_DURABLE_TARGET_VERIFIED_FENCED' "$art/$name.txt"
  # Start a separate fresh synthetic install; observe default categories, do not seed that fixture.
  adb -s "$serial" uninstall "$package"
  adb -s "$serial" install "$app"
  name='KanataP7CapacityOpenUiTest#nativeSettingsDialogPreservesFreshCategoryOnlyVault'
  run_instrumentation "$name" 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=SETTINGS_ROTATION_OBSERVED_FIRST_UNLOCK_CATEGORY_ONLY' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=SETTINGS_ROTATION_NATIVE_DIALOG_CATEGORY_ONLY_VERIFIED_FENCED' "$art/$name.txt"
elif [[ "$mode" == --native-reauth ]]; then
  name='KanataP7CapacityOpenUiTest#observesLiveCapacityAndVerifiesSnapshotDuringSend'
  run_instrumentation "$name" 1 -e p7ColdChat true
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=FIRST_INSTALL_VERIFIED_EXISTING_LOCK_INODE_RETAINED' "$art/$name.txt"
  # These are separate assertions: a green wrapper alone is not proof of the Settings flow.
  for marker in RESTORE_REVIEW_REAUTH_EXACT_MESSAGE_READBACK \
      P7_LIVE_WORKER_CHAT_BACKGROUND_REFUSED \
      P7_LIVE_WORKER_CHAT_OLD_NATIVE_SCOPE_REFUSED \
      P7_LIVE_WORKER_CHAT_OLD_NATIVE_AUTH_REFUSED \
      P7_LIVE_WORKER_CHAT_NO_NATIVE_AUTH_REFUSED \
      P7_LIVE_WORKER_TYPED_CHAT_READBACK_VERIFIED \
      RESTORE_REVIEW_RESUMED_ORDINARY_WRITE_VERIFIED \
      SETTINGS_RESTORE_NATIVE_WRONG_PASSWORD_NO_WRITE \
      SETTINGS_RESTORE_SELECTED_DOCUMENT_DISCARDED_NO_WRITE \
      RESTORE_REVIEW_MAIN_ACTIVITY_REAL_GRANT_AFTER_FRESH_OWNER \
      SETTINGS_RESTORE_OWNED_SOURCE_BOUND_TO_STAGE \
      SETTINGS_RESTORE_OWNED_STAGE_DETACHED_TARGET_READY_READBACK \
      SETTINGS_RESTORE_OWNED_FIXTURE_STAGED_NO_COMMIT; do
    grep -Fxq "INSTRUMENTATION_STATUS: p7_replay_stage=$marker" "$art/$name.txt"
  done
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_COMMITTED_CHAT_COLD_CHECKPOINT' "$art/$name.txt"
  require_isolated_process_exit
  name='KanataP7CapacityOpenUiTest#freshProcessAuthenticatesAndReadsBothCommittedChatMessages'
  run_instrumentation "$name" 1 -e p7ColdChat true
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_COLD_NATIVE_ONLY_CLOSED_IMAGE_READBACK' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_COLD_NATIVE_WORKER_READBACK_NO_WEB' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_COLD_WORKER_AUTH_TYPED_CHAT_READBACK_VERIFIED' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_AUTH_LIVE_WORKER_TURN_COMMITTED' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_AUTH_TURN_COLD_CHECKPOINT' "$art/$name.txt"
  require_isolated_process_exit
  name='KanataP7CapacityOpenUiTest#independentProcessReadsNativeCommittedTurnBeforeWebUnlock'
  run_instrumentation "$name" 1 -e p7ColdChat true
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_AUTH_TURN_INDEPENDENT_COLD_READBACK' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_COLD_TURN_REAL_PASSWORD_PROMPT_VERIFIED' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_COLD_WORKER_TURN_COMMITTED_NO_WEB' "$art/$name.txt"
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_COLD_WORKER_TURN_CHECKPOINT' "$art/$name.txt"
  require_isolated_process_exit
  name='KanataP7CapacityOpenUiTest#independentProcessReadsNativeColdTurn'
  run_instrumentation "$name" 1 -e p7ColdChat true
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=P7_NATIVE_COLD_WORKER_TURN_INDEPENDENT_READBACK' "$art/$name.txt"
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
  run_instrumentation KanataP7OrdinaryPreferenceInventoryTest 3
  run_instrumentation KanataP7PersistedAuthOnDeviceTest 1
  run_instrumentation KanataP7PersistedAuthProbeTest 1
  run_instrumentation KanataP7AuthoritativeBootstrapTest 2
  run_instrumentation KanataP7FirstGenerationStageTest 1
  run_instrumentation KanataP7StagedNativeRewrapTest 3
  run_instrumentation KanataP7CredentialFrameStoreTest 1
  run_instrumentation KanataP7CredentialEnvelopeTest 1
  run_instrumentation KanataP7CredentialHeadBindingTest 1
  run_instrumentation KanataP7ActiveEnvelopeProofTest 7
  run_instrumentation KanataP7CredentialBridgeAssemblyTest 15
  run_instrumentation KanataP7NativeCredentialPromptTest 3
  run_instrumentation KanataP7ConnectionOwnerPinTest 4
  run_instrumentation KanataP7StagedRowStatementTest 2
  run_instrumentation KanataP7AuthenticatedReferenceStagingTest 4
  run_instrumentation 'KanataP7ReferenceRestoreColdTest#publishPendingRestoreCheckpoints' 1
  adb -s "$serial" shell am force-stop "$package"
  run_instrumentation 'KanataP7ReferenceRestoreColdTest#separateProcessReplaysTarget' 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=COLD_ISOLATED_RESTORE_TARGET_READY_READBACK' "$art/KanataP7ReferenceRestoreColdTest#separateProcessReplaysTarget.txt"
  adb -s "$serial" shell am force-stop "$package"

  run_instrumentation 'KanataP7ReferenceRestoreColdTest#separateProcessReplaysPrevious' 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=COLD_ISOLATED_RESTORE_PREVIOUS_READY_READBACK' "$art/KanataP7ReferenceRestoreColdTest#separateProcessReplaysPrevious.txt"
  adb -s "$serial" shell am force-stop "$package"
  run_instrumentation 'KanataP7ReferenceRestoreColdTest#separateProcessPreparedKeepsPreviousUntilExplicitAbort' 1
  grep -Fxq 'INSTRUMENTATION_STATUS: p7_replay_stage=COLD_ISOLATED_PREPARED_DID_NOT_PUBLISH_TARGET' "$art/KanataP7ReferenceRestoreColdTest#separateProcessPreparedKeepsPreviousUntilExplicitAbort.txt"
  run_instrumentation KanataP7RestoreStageReviewTest 5
  timeout 420 node docs/qa/kanata-continuous/p7/verify-p7-ui-smoke-ci.mjs "$serial"
fi
