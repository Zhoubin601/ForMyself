#!/usr/bin/env bash
set -euo pipefail

# Fresh enrollment and legacy migration are independent, destructive only
# within their own dedicated disposable emulator. Default remains all cases.
suite="${1:-all}"
[[ "$#" -le 1 ]]
case "$suite" in all|fresh|fresh-rollback|fresh-initial|fresh-initial-rollback|legacy|directory-create|preset-seed|social-scene|social-scene-stale|summary-actual|summary-actual-stale|memory-actual|memory-actual-stale|due-foreground|contact-actual|contact-actual-revoked|contact-ui-granted|contact-ui-denied|postreply-auto|social-ui-actual|social-ui-zero|memory-review-adopt|memory-review-dismiss) ;; *) echo "Unknown ordinary suite: $suite" >&2; exit 2;; esac

results="$PWD/p7-ordinary-fence-results"
mkdir -p "$results"
cd android
# One lane only: package an ordinary unsigned release for static inventory.
# Never install, sign or upload the release APK; this is not activation.
if [[ "$suite" == fresh-initial ]]; then
    bash ./gradlew --no-daemon --max-workers=2 :app:assembleRelease
fi
bash ./gradlew --no-daemon --max-workers=2 -PkanataOrdinaryEnrollmentRehearsal=true :app:assembleDebug :app:assembleDebugAndroidTest
cd ..

# Both immutable APKs must contain matching canonical schema, default-preset and migration catalog plans.
# Retain the three digests with the independent cold-stage evidence; do not install a mixed build.
python3 scripts/verify-kanata-p7-bootstrap-apks.py \
    android/app/build/outputs/apk/debug/app-debug.apk \
    android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk | tee "$results/bootstrap-apk-plan.txt"
if [[ "$suite" == fresh-initial ]]; then
    python3 scripts/verify-kanata-p7-bootstrap-apks.py --release \
        android/app/build/outputs/apk/release/app-release-unsigned.apk \
        android/app/build/outputs/apk/debug/app-debug.apk | tee "$results/bootstrap-release-apk-plan.txt"
fi

# This entry point is for the dedicated, disposable emulator only.
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ||
   "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 34 ]]
app=com.yubin.formyself
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
klass="$app.KanataP7OrdinaryEnrollmentFenceTest"
adb install -t android/app/build/outputs/apk/debug/app-debug.apk
adb install -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

run_case() {
    local method="$1" log="$2"
    shift 2
    # Hang watchdog for CI transport only, not an app performance gate.
    # Preserve the incomplete output and fail the job rather than skip, retry,
    # or silently count the case. Only the disposable packages may be stopped.
    local status
    # Only fixed signed disposable stage tags, never arbitrary logcat or data.
    local group_diag=false rotation_diag=false card_diag=false
    case "$method" in ordinaryNativeSafCardCold|ordinaryNativeCardImportCold) card_diag=true;; esac
    case "$method" in ordinaryFreshInitialRotationNativeCeremony) rotation_diag=true;; esac
    case "$method" in ordinaryRepeatGroupProviderAndCold|ordinaryGroupBatchCold|ordinaryPartialGroupColdRefusesReplay) group_diag=true;; esac
    if timeout --kill-after=20s 10m adb shell am instrument -w -r -e class "$klass#$method" \
        -e p7DisposableOrdinaryEmulator true "$@" "$runner" | tr -d '\r' | tee "$log"; then
        :
    else
        status=$?
        if [[ "$group_diag" == true ]]; then
            adb logcat -d -v brief -s 'P7GroupReply:I' '*:S' | tr -d '\r' | tee "$log.group-stages.txt" || true
        fi
        if [[ "$rotation_diag" == true ]]; then adb logcat -d -v brief -s 'P7RotationCeremony:I' '*:S' | tr -d '\r' | tee "$log.rotation-stages.txt" || true; fi
        if [[ "$card_diag" == true ]]; then adb logcat -d -v brief -s 'P7CardStage:I' '*:S' | tr -d '\r' | tee "$log.card-stages.txt" || true; fi
        printf 'P7_CI_CASE_TRANSPORT_FAILURE method=%s exit=%s\n' "$method" "$status" | tee -a "$log" >&2
        if [[ "$status" == 124 || "$status" == 137 ]]; then
            printf 'P7_CI_CASE_WATCHDOG method=%s\n' "$method" | tee -a "$log" >&2
            timeout 15s adb shell am force-stop "$app.test" || true
            timeout 15s adb shell am force-stop "$app" || true
        fi
        return "$status"
    fi
    if [[ "$group_diag" == true ]]; then
        adb logcat -d -v brief -s 'P7GroupReply:I' '*:S' | tr -d '\r' | tee "$log.group-stages.txt" || true
    fi
    if [[ "$rotation_diag" == true ]]; then adb logcat -d -v brief -s 'P7RotationCeremony:I' '*:S' | tr -d '\r' | tee "$log.rotation-stages.txt" || true; fi
        if [[ "$card_diag" == true ]]; then adb logcat -d -v brief -s 'P7CardStage:I' '*:S' | tr -d '\r' | tee "$log.card-stages.txt" || true; fi
    grep -Fxq 'OK (1 test)' "$log"
    grep -Fxq 'INSTRUMENTATION_CODE: -1' "$log"
    ! grep -Eq '^(FAILURES|INSTRUMENTATION_FAILED:|INSTRUMENTATION_ABORTED:)' "$log"
}

# Common nine independent native stages for initial and restored sources.
# Callers retain selected HEAD / IDs for the later UI proof.
# Real small JSON DocumentsUI import on the same post-lifecycle native store.
run_lifecycle_saf_card() {
    local prior="$1" db="$2" route="$3" rollback="$4" direction="$5" label="$6"
    local cold log pid observed_db card=none version=none obs_card obs_version
    for cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/card-saf-lifecycle-$label-$route-$cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinarySafCardTest run_case ordinaryNativeSafCardCold "$log" -e p7PriorFixturePid "$prior" -e p7SafCardBeforeDb "$db" -e p7SafCardCold "$cold" -e p7SafCardPng false -e p7SafCardLimit false -e p7SafCardRoute "$route" -e p7SafCardRollback "$rollback" -e p7SafCardRotationDirection "$direction" -e p7SafCardId "$card" -e p7SafCardVersion "$version"
        pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardPid=\([0-9]*\)$/\1/p' "$log")"
        observed_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardDb=\([0-9a-f]*\)$/\1/p' "$log")"
        obs_card="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardId=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
        obs_version="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardVersion=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
        [[ "$pid" =~ ^[1-9][0-9]*$ && "$pid" != "$prior" && "$observed_db" =~ ^[0-9a-f]{64}$ && "$obs_card" != none && -n "$obs_card" && "$obs_version" != none && -n "$obs_version" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinarySafCardRoute=$route" "$log"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinarySafCardCold=$cold" "$log"
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinarySafCardExactSource=true' "$log"
        if [[ "$cold" == true ]]; then
            [[ "$observed_db" == "$db" && "$obs_card" == "$card" && "$obs_version" == "$version" ]]
        else
            [[ "$observed_db" != "$db" ]]
        fi
        prior="$pid";db="$observed_db";card="$obs_card";version="$obs_version"
    done
    lifecycle_card_final_pid="$prior";lifecycle_card_final_db="$db"
}

run_fresh_rotation() {
    local initial="$1" rotation_source="$2" rotation_prior_reply="$3"
    rotation_digest="none"
    rotation_head="none"
    for rotation_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-rotation-stage-$rotation_cold.txt"
        if [[ "$initial" == true && "$rotation_cold" == false ]]; then
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshInitialRotationNativeCeremony "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshInitialRotation true -e p7FreshRotationPhase STAGE
            grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRotationNativeCeremony=STAGE' "$log"
        else
            klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshRestoredRotationStageAndColdVerification "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRotationCold "$rotation_cold" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshInitialRotation "$initial" -e p7FreshRestoredFullSource "$rotation_source" -e p7FreshRestoredFullReply "$rotation_prior_reply"
        fi
        rotation_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationDigest=\([0-9a-f]*\)$/\1/p' "$log")"
        observed_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationHead=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$rotation_pid" =~ ^[1-9][0-9]*$ && "$rotation_pid" != "$previous_pid" && "$observed_digest" =~ ^[0-9a-f]{64}$ && "$observed_head" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotationCold=$rotation_cold" "$log"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotationInitial=$initial" "$log"
        if [[ "$rotation_cold" == true ]]; then
            [[ "$observed_digest" == "$rotation_digest" && "$observed_head" == "$rotation_head" ]]
        fi
        rotation_digest="$observed_digest"
        rotation_head="$observed_head"
        previous_pid="$rotation_pid"
        rotation_original="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationOriginal=\(gen-[0-9a-f-]*\)$/\1/p' "$log")"
        [[ "$rotation_original" =~ ^gen-[0-9a-f-]{36}$ ]]
    done
    rotation_direction=target
    rotation_decide=DECIDE_TARGET
    if [[ "$scenario" == pre-head-rollback ]]; then rotation_direction=previous; rotation_decide=DECIDE_PREVIOUS; fi
    for rotation_phase in PREPARE "$rotation_decide" VERIFY FINALIZE READ_FINALIZED; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-rotation-phase-$rotation_phase.txt"
        if [[ "$initial" == true && "$rotation_phase" != VERIFY && "$rotation_phase" != READ_FINALIZED ]]; then
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshInitialRotationNativeCeremony "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRotationPhase "$rotation_phase" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationOriginal "$rotation_original" -e p7FreshInitialRotation true
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotationNativeCeremony=$rotation_phase" "$log"
        else
            klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshRestoredRotationDecisionAndColdReadback "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRotationPhase "$rotation_phase" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationOriginal "$rotation_original" -e p7FreshInitialRotation "$initial" -e p7FreshRestoredFullSource "$rotation_source" -e p7FreshRestoredFullReply "$rotation_prior_reply"
        fi
        rotation_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationPhasePid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationPhaseHead=\([0-9a-f]*\)$/\1/p' "$log")"
        observed_active="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationPhaseActive=\(gen-[0-9a-f-]*\)$/\1/p' "$log")"
        [[ "$rotation_pid" =~ ^[1-9][0-9]*$ && "$rotation_pid" != "$previous_pid" && "$observed_head" =~ ^[0-9a-f]{64}$ && "$observed_active" =~ ^gen-[0-9a-f-]{36}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotationPhase=$rotation_phase" "$log"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotationInitial=$initial" "$log"
        if [[ "$rotation_phase" == VERIFY || "$rotation_phase" == READ_FINALIZED ]]; then [[ "$observed_head" == "$rotation_head" ]]; else [[ "$observed_head" != "$rotation_head" ]]; fi
        if [[ "$rotation_phase" == PREPARE ]]; then [[ "$observed_active" == "$rotation_original" ]]; elif [[ "$rotation_phase" == "$rotation_decide" ]]; then
            [[ "$observed_active" != "$rotation_original" ]]; rotation_selected="$observed_active"
        else [[ "$observed_active" == "$rotation_selected" ]]; fi
        rotation_head="$observed_head"
        previous_pid="$rotation_pid"
    done
    rotation_message=none
    rotation_reply=none
    for rotation_resume_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-rotation-resume-$rotation_resume_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshRotatedNativeSessionAndIndependentReadback "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRotationResumeCold "$rotation_resume_cold" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected" -e p7FreshRotationOriginal "$rotation_original" -e p7FreshRotationResumeMessage "$rotation_message" -e p7FreshRotationResumeReply "$rotation_reply" -e p7NativeVaultDigest "$native_vault_digest" -e p7FreshInitialRotation "$initial" -e p7FreshRestoredFullSource "$rotation_source" -e p7FreshRestoredFullReply "$rotation_prior_reply"
        rotation_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationResumePid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationResumeMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
        observed_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotationResumeReply=\([0-9a-f-]*\)$/\1/p' "$log")"
        [[ "$rotation_pid" =~ ^[1-9][0-9]*$ && "$rotation_pid" != "$previous_pid" && "$observed_message" =~ ^[0-9a-f-]{36}$ && "$observed_reply" =~ ^[0-9a-f-]{36}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotationResumeCold=$rotation_resume_cold" "$log"
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRotationVaultVerified=true' "$log"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotationInitial=$initial" "$log"
        if [[ "$rotation_resume_cold" == true ]]; then [[ "$rotation_message" == "$observed_message" && "$rotation_reply" == "$observed_reply" ]]; fi
        rotation_message="$observed_message"
        rotation_reply="$observed_reply"
        previous_pid="$rotation_pid"
    done
    selected_vault_intent=none
    selected_vault_target=none
    for selected_vault_phase in intent complete cold; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-rotated-vault-$selected_vault_phase.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshRotatedSelectedVaultEditAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7SelectedVaultPhase "$selected_vault_phase" -e p7SelectedVaultIntent "$selected_vault_intent" -e p7SelectedVaultTarget "$selected_vault_target" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshRotationDirection "$rotation_direction" -e p7NativeVaultDigest "$native_vault_digest"
        vault_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshSelectedVaultPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_intent="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshSelectedVaultIntent=\([0-9a-f]*\)$/\1/p' "$log")"
        observed_target="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshSelectedVaultTarget=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$vault_pid" =~ ^[1-9][0-9]*$ && "$vault_pid" != "$previous_pid" && "$observed_intent" =~ ^[0-9a-f]{64}$ && "$observed_target" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshSelectedVaultPhase=$selected_vault_phase" "$log"
        if [[ "$selected_vault_phase" != intent ]]; then
            [[ "$selected_vault_intent" == "$observed_intent" && "$selected_vault_target" == "$observed_target" ]]
        fi
        selected_vault_intent="$observed_intent"
        selected_vault_target="$observed_target"
        previous_pid="$vault_pid"
    done
    selected_vault_ui_digest=none
    for selected_vault_ui_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-rotated-vault-ui-$selected_vault_ui_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshVaultUiAddAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7VaultUiCold "$selected_vault_ui_cold" -e p7VaultUiRotated true -e p7NativeVaultDigest "$selected_vault_target" -e p7VaultUiDigest "$selected_vault_ui_digest" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationExpectedHead "$rotation_head"
        vault_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshVaultUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_ui="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshVaultUiDigest=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$vault_pid" =~ ^[1-9][0-9]*$ && "$vault_pid" != "$previous_pid" && "$observed_ui" =~ ^[0-9a-f]{64}$ && "$selected_vault_target" != "$observed_ui" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshVaultUiCold=$selected_vault_ui_cold" "$log"
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshVaultUiRotated=true' "$log"
        if [[ "$selected_vault_ui_cold" == true ]]; then [[ "$selected_vault_ui_digest" == "$observed_ui" ]]; fi
        selected_vault_ui_digest="$observed_ui"
        previous_pid="$vault_pid"
    done
}

# Selected native password, real WebView controls and portable SAF file.
run_fresh_rotated_ui_and_backup() {
    local initial="$1" prior_source="$2" prior_reply="$3"
    rotated_ui_message=none
    for ui_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-rotated-ui-$ui_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshRotatedUiColdRoundTrip "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshInitialRotation "$initial" -e p7FreshRotatedUiCold "$ui_cold" -e p7FreshRotatedPriorSource "$prior_source" -e p7FreshRotatedPriorReply "$prior_reply" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected" -e p7FreshRotationOriginal "$rotation_original" -e p7FreshRotationResumeMessage "$rotation_message" -e p7FreshRotationResumeReply "$rotation_reply" -e p7FreshRotatedUiMessageId "$rotated_ui_message"
        ui_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotatedUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRotatedUiMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
        [[ "$ui_pid" =~ ^[1-9][0-9]*$ && "$ui_pid" != "$previous_pid" && "$observed_message" =~ ^[0-9a-f-]{36}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotatedUiCold=$ui_cold" "$log"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotatedInitial=$initial" "$log"
        if [[ "$ui_cold" == true ]]; then [[ "$rotated_ui_message" == "$observed_message" ]]; fi
        rotated_ui_message="$observed_message"
        previous_pid="$ui_pid"
    done
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    log="$results/publish-$scenario-fresh-rotated-backup-ui.txt"
    klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case exportsFirstGenerationFromActualSettingsUi "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRotatedBackup true -e p7FreshInitialRotation "$initial" -e p7FreshRotationOriginal "$rotation_original" -e p7FreshRotationDirection "$rotation_direction"
    export_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshBackupPid=\([0-9][0-9]*\)$/\1/p' "$log")"
    rotated_filename="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshExportFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
    rotated_refused="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRefusedFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
    [[ "$export_pid" =~ ^[1-9][0-9]*$ && "$export_pid" != "$previous_pid" && "$rotated_filename" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$rotated_refused" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$rotated_filename" != "$rotated_refused" && "$rotated_filename" != "$filename" ]]
    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRotatedBackupUi=true' "$log"
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotatedInitial=$initial" "$log"
    [[ "$(adb shell stat -c %s "/sdcard/Download/$rotated_refused" | tr -d '\r')" == 0 ]]
    exported="$(mktemp)"
    trap 'rm -f "$exported"' EXIT
    adb pull "/sdcard/Download/$rotated_filename" "$exported"
    [[ -s "$exported" ]]
    rotated_export_hash="$(sha256sum "$exported" | cut -d' ' -f1)"
    [[ "$rotated_export_hash" =~ ^[0-9a-f]{64}$ ]]
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    adb shell -T "run-as $app sh -c 'umask 077; mkdir -p cache; cat > cache/p7-fresh-rotated-export.kpb1'" < "$exported"
    rm -f "$exported"
    trap - EXIT
    log="$results/publish-$scenario-fresh-rotated-backup-cold.txt"
    klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case firstGenerationSettingsExportColdSemanticReadback "$log" -e p7PriorFixturePid "$export_pid" -e p7FreshRotatedBackup true -e p7FreshInitialRotation "$initial" -e p7FreshRotationOriginal "$rotation_original" -e p7FreshRotationDirection "$rotation_direction" -e p7ExportedSha "$rotated_export_hash" -e p7FreshSyntheticUiSourceId "$fresh_synthetic_source" -e p7FreshSyntheticUiReplyId "$fresh_synthetic_reply" -e p7FreshRestoredFullSource "$prior_source" -e p7FreshRestoredFullReply "$prior_reply" -e p7FreshRotationResumeMessage "$rotation_message" -e p7FreshRotationResumeReply "$rotation_reply" -e p7FreshRotatedUiMessageId "$rotated_ui_message"
    rotated_backup_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshBackupColdPid=\([0-9][0-9]*\)$/\1/p' "$log")"
    [[ "$rotated_backup_pid" =~ ^[1-9][0-9]*$ && "$rotated_backup_pid" != "$export_pid" ]]
    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRotatedBackupColdVerified=true' "$log"
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRotatedInitial=$initial" "$log"
    previous_pid="$rotated_backup_pid"
    repeat_stage=none
    repeat_source_only=none
    repeat_source_hash=none
    for repeat_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-repeat-restore-stage-$repeat_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case repeatRestoreAfterRotationStageAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatRestoreCold "$repeat_cold" -e p7RepeatRestoreStage "$repeat_stage" -e p7RepeatRestoreSourceOnly "$repeat_source_only" -e p7RepeatRestoreSourceHash "$repeat_source_hash" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshRotationDirection "$rotation_direction" -e p7ExportedSha "$rotated_export_hash" -e p7FreshRotatedUiMessageId "$rotated_ui_message" -e p7FreshRotationResumeMessage "$rotation_message" -e p7FreshRotationResumeReply "$rotation_reply"
        repeat_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatRestorePid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_stage="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatRestoreStage=\([0-9a-f]*\)$/\1/p' "$log")"
        observed_only="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatRestoreSourceOnly=\([0-9a-f-]*\)$/\1/p' "$log")"
        observed_hash="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatRestoreSourceHash=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$repeat_pid" =~ ^[1-9][0-9]*$ && "$repeat_pid" != "$previous_pid" && "$observed_stage" =~ ^[0-9a-f]{64}$ && "$observed_only" =~ ^[0-9a-f-]{36}$ && "$observed_hash" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRepeatRestoreCold=$repeat_cold" "$log"
        if [[ "$repeat_cold" == true ]]; then
            [[ "$repeat_stage" == "$observed_stage" && "$repeat_source_only" == "$observed_only" && "$repeat_source_hash" == "$observed_hash" ]]
        fi
        repeat_stage="$observed_stage"
        repeat_source_only="$observed_only"
        repeat_source_hash="$observed_hash"
        previous_pid="$repeat_pid"
    done
    repeat_head="$rotation_head"
    repeat_direction="$rotation_direction"
    repeat_decide=DECIDE_PREVIOUS
    [[ "$repeat_direction" != target ]] || repeat_decide=DECIDE_TARGET
    repeat_selected=none
    for repeat_phase in PREPARE "$repeat_decide" VERIFY FINALIZE READ_FINALIZED; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-repeat-restore-decision-$repeat_phase.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case repeatRestoreDecisionAndIndependentColdReadback "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatRestorePhase "$repeat_phase" -e p7RepeatRestoreDirection "$repeat_direction" -e p7RepeatRestoreHead "$repeat_head" -e p7RepeatRestoreStage "$repeat_stage" -e p7RepeatRestoreSourceOnly "$repeat_source_only" -e p7RepeatRestoreSourceHash "$repeat_source_hash" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected" -e p7FreshRotatedUiMessageId "$rotated_ui_message" -e p7FreshRotationResumeMessage "$rotation_message" -e p7FreshRotationResumeReply "$rotation_reply"
        repeat_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatDecisionPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatDecisionHead=\([0-9a-f]*\)$/\1/p' "$log")"
        observed_active="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatDecisionActive=\(gen-[0-9a-f-]*\)$/\1/p' "$log")"
        [[ "$repeat_pid" =~ ^[1-9][0-9]*$ && "$repeat_pid" != "$previous_pid" && "$observed_head" =~ ^[0-9a-f]{64}$ && "$observed_active" =~ ^gen-[0-9a-f-]{36}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRepeatDecisionPhase=$repeat_phase" "$log"
        if [[ "$repeat_phase" == VERIFY || "$repeat_phase" == READ_FINALIZED ]]; then [[ "$observed_head" == "$repeat_head" ]]; else [[ "$observed_head" != "$repeat_head" ]]; fi
        if [[ "$repeat_phase" == PREPARE ]]; then [[ "$observed_active" == "$rotation_selected" ]]; elif [[ "$repeat_phase" == "$repeat_decide" ]]; then
            [[ "$observed_active" != "$rotation_selected" ]]; repeat_selected="$observed_active"
        else [[ "$observed_active" == "$repeat_selected" ]]; fi
        if [[ "$repeat_phase" == READ_FINALIZED ]]; then
            grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRepeatDecisionVaultAndDbVerified=true' "$log"
        fi
        repeat_head="$observed_head"
        previous_pid="$repeat_pid"
    done
    repeat_message=none
    repeat_reply=none
    repeat_hash=none
    for repeat_resume_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-repeat-restore-resume-$repeat_resume_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case repeatRestoredNativeSessionAndIndependentReadback "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatResumeCold "$repeat_resume_cold" -e p7RepeatRestoreDirection "$repeat_direction" -e p7RepeatRestoreHead "$repeat_head" -e p7RepeatRestoreStage "$repeat_stage" -e p7RepeatRestoreSelected "$repeat_selected" -e p7RepeatRestoreSourceOnly "$repeat_source_only" -e p7RepeatRestoreSourceHash "$repeat_source_hash" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDigest "$rotation_digest" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected" -e p7FreshRotatedUiMessageId "$rotated_ui_message" -e p7FreshRotationResumeMessage "$rotation_message" -e p7FreshRotationResumeReply "$rotation_reply" -e p7RepeatResumeMessage "$repeat_message" -e p7RepeatResumeReply "$repeat_reply" -e p7RepeatResumeHash "$repeat_hash"
        repeat_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatResumePid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatResumeMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
        observed_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatResumeReply=\([0-9a-f-]*\)$/\1/p' "$log")"
        observed_hash="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatResumeHash=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$repeat_pid" =~ ^[1-9][0-9]*$ && "$repeat_pid" != "$previous_pid" && "$observed_message" =~ ^[0-9a-f-]{36}$ && "$observed_reply" =~ ^[0-9a-f-]{36}$ && "$observed_hash" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRepeatResumeCold=$repeat_resume_cold" "$log"
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRepeatResumeVaultVerified=true' "$log"
        if [[ "$repeat_resume_cold" == true ]]; then
            [[ "$repeat_message" == "$observed_message" && "$repeat_reply" == "$observed_reply" && "$repeat_hash" == "$observed_hash" ]]
        fi
        repeat_message="$observed_message"
        repeat_reply="$observed_reply"
        repeat_hash="$observed_hash"
        previous_pid="$repeat_pid"
    done
    repeat_vault_revision=none
    repeat_vault_intent=none
    repeat_vault_historical=none
    for repeat_vault_phase in intent complete cold; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-repeat-vault-$repeat_vault_phase.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case repeatRestoredVaultEditAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatVaultPhase "$repeat_vault_phase" -e p7RepeatVaultRevision "$repeat_vault_revision" -e p7RepeatVaultIntent "$repeat_vault_intent" -e p7RepeatRestoreHead "$repeat_head" -e p7RepeatRestoreStage "$repeat_stage" -e p7RepeatRestoreSourceHash "$repeat_source_hash" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected" -e p7RepeatResumeHash "$repeat_hash" -e p7RepeatResumeMessage "$repeat_message" -e p7RepeatResumeReply "$repeat_reply"
        repeat_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatVaultPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatVaultRevision=\([0-9a-f]*\)$/\1/p' "$log")"
        observed_intent="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatVaultIntent=\([0-9a-f]*\)$/\1/p' "$log")"
        observed_historical="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatVaultHistoricalHead=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$repeat_pid" =~ ^[1-9][0-9]*$ && "$repeat_pid" != "$previous_pid" && "$observed_revision" =~ ^[0-9a-f]{64}$ && "$observed_intent" =~ ^[0-9a-f]{64}$ && "$observed_historical" =~ ^[0-9a-f]{64}$ && "$observed_revision" != "$selected_vault_ui_digest" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRepeatVaultPhase=$repeat_vault_phase" "$log"
        if [[ "$repeat_vault_phase" != intent ]]; then
            [[ "$repeat_vault_revision" == "$observed_revision" && "$repeat_vault_intent" == "$observed_intent" && "$repeat_vault_historical" == "$observed_historical" ]]
        fi
        repeat_vault_revision="$observed_revision"
        repeat_vault_intent="$observed_intent"
        repeat_vault_historical="$observed_historical"
        previous_pid="$repeat_pid"
    done
    repeat_ui_message=none
    repeat_ui_vault=none
    for repeat_ui_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-repeat-ui-$repeat_ui_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryRepeatRestoredChatAndVaultUiCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatUiCold "$repeat_ui_cold" -e p7RepeatUiMessage "$repeat_ui_message" -e p7RepeatUiVaultRevision "$repeat_ui_vault" -e p7RepeatVaultRevision "$repeat_vault_revision" -e p7RepeatRestoreHead "$repeat_head" -e p7RepeatRestoreDirection "$repeat_direction" -e p7RepeatRestoreSelected "$repeat_selected" -e p7RepeatRestoreSourceHash "$repeat_source_hash" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected" -e p7FreshRotatedUiMessageId "$rotated_ui_message" -e p7RepeatResumeMessage "$repeat_message" -e p7RepeatResumeReply "$repeat_reply"
        repeat_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatUiMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
        observed_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatUiVaultRevision=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$repeat_pid" =~ ^[1-9][0-9]*$ && "$repeat_pid" != "$previous_pid" && "$observed_message" =~ ^[0-9a-f-]{36}$ && "$observed_revision" =~ ^[0-9a-f]{64}$ && "$observed_revision" != "$repeat_vault_revision" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRepeatUiCold=$repeat_ui_cold" "$log"
        if [[ "$repeat_ui_cold" == true ]]; then
            [[ "$repeat_ui_message" == "$observed_message" && "$repeat_ui_vault" == "$observed_revision" ]]
        fi
        repeat_ui_message="$observed_message"
        repeat_ui_vault="$observed_revision"
        previous_pid="$repeat_pid"
    done
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    log="$results/publish-$scenario-repeat-backup-ui.txt"
    klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case repeatRestoredSettingsExportViaActualPicker "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatRestoreHead "$repeat_head" -e p7RepeatRestoreSelected "$repeat_selected" -e p7RepeatRestoreSourceHash "$repeat_source_hash" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7RepeatUiVaultRevision "$repeat_ui_vault" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected"
    export_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatExportPid=\([0-9][0-9]*\)$/\1/p' "$log")"
    repeat_filename="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatExportFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
    repeat_refused="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatRefusedFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
    repeat_export_selected_hash="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatExportSelectedHash=\([0-9a-f]*\)$/\1/p' "$log")"
    [[ "$export_pid" =~ ^[1-9][0-9]*$ && "$export_pid" != "$previous_pid" && "$repeat_filename" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$repeat_refused" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$repeat_filename" != "$repeat_refused" && "$repeat_filename" != "$rotated_filename" && "$repeat_export_selected_hash" =~ ^[0-9a-f]{64}$ ]]
    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRepeatExportUiVerified=true' "$log"
    [[ "$(adb shell stat -c %s "/sdcard/Download/$repeat_refused" | tr -d '\r')" == 0 ]]
    exported="$(mktemp)"
    trap 'rm -f "$exported"' EXIT
    adb pull "/sdcard/Download/$repeat_filename" "$exported"
    [[ -s "$exported" ]]
    repeat_export_hash="$(sha256sum "$exported" | cut -d' ' -f1)"
    [[ "$repeat_export_hash" =~ ^[0-9a-f]{64}$ ]]
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    adb shell -T "run-as $app sh -c 'umask 077; mkdir -p cache; cat > cache/p7-repeat-restored-export.kpb1'" < "$exported"
    rm -f "$exported"
    trap - EXIT
    log="$results/publish-$scenario-repeat-backup-cold.txt"
    klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case repeatRestoredSettingsExportIndependentSemanticReadback "$log" -e p7PriorFixturePid "$export_pid" -e p7RepeatRestoreHead "$repeat_head" -e p7RepeatRestoreSelected "$repeat_selected" -e p7RepeatRestoreDirection "$repeat_direction" -e p7RepeatRestoreSourceHash "$repeat_source_hash" -e p7RepeatRestoreSourceOnly "$repeat_source_only" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7RepeatUiVaultRevision "$repeat_ui_vault" -e p7RepeatUiMessage "$repeat_ui_message" -e p7RepeatResumeMessage "$repeat_message" -e p7RepeatResumeReply "$repeat_reply" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDirection "$rotation_direction" -e p7FreshRotationSelected "$rotation_selected" -e p7FreshRotatedUiMessageId "$rotated_ui_message" -e p7FreshRotationResumeMessage "$rotation_message" -e p7FreshRotationResumeReply "$rotation_reply" -e p7RepeatExportSelectedHash "$repeat_export_selected_hash" -e p7ExportedSha "$repeat_export_hash"
    repeat_backup_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRepeatExportColdPid=\([0-9][0-9]*\)$/\1/p' "$log")"
    [[ "$repeat_backup_pid" =~ ^[1-9][0-9]*$ && "$repeat_backup_pid" != "$export_pid" ]]
    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRepeatExportSemanticVerified=true' "$log"
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRepeatExportColdFileHash=$repeat_export_hash" "$log"
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRepeatExportColdSelectedHash=$repeat_export_selected_hash" "$log"
    previous_pid="$repeat_backup_pid"
    manage_revision="$repeat_ui_vault"
    for manage_phase in edit delete cold; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-repeat-vault-manage-$manage_phase.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryRepeatVaultManageExistingAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7VaultManagePhase "$manage_phase" -e p7VaultManagePrior "$manage_revision" -e p7RepeatRestoreHead "$repeat_head" -e p7RepeatRestoreVaultDigest "$selected_vault_ui_digest" -e p7FreshRotationExpectedHead "$rotation_head" -e p7FreshRotationDirection "$rotation_direction" -e p7RepeatExportSelectedHash "$repeat_export_selected_hash"
        manage_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryVaultManagePid=\([0-9][0-9]*\)$/\1/p' "$log")"
        observed_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryVaultManageRevision=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$manage_pid" =~ ^[1-9][0-9]*$ && "$manage_pid" != "$previous_pid" && "$observed_revision" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryVaultManagePhase=$manage_phase" "$log"
        if [[ "$manage_phase" == cold ]]; then [[ "$manage_revision" == "$observed_revision" ]]; else [[ "$manage_revision" != "$observed_revision" ]]; fi
        manage_revision="$observed_revision"
        previous_pid="$manage_pid"
    done
    directory_db="$repeat_export_selected_hash"
    directory_wr="0"
    directory_cr="0"
    directory_message="none"
    # ADB shell joins arguments, so an empty -e value would consume the next flag.
    # The initial phase ignores these nonempty sentinels; cold requires the real receipts.
    for directory_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-directory-rename-$directory_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryRepeatDirectoryRenameAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatRestoreHead "$repeat_head" -e p7VaultManagePrior "$manage_revision" -e p7FreshRotationDirection "$rotation_direction" -e p7DirectoryCold "$directory_cold" -e p7DirectoryPriorDb "$directory_db" -e p7DirectoryWorldRevision "$directory_wr" -e p7DirectoryConvRevision "$directory_cr" -e p7DirectoryMessage "$directory_message"
        directory_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDirectoryPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        obs_wr="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDirectoryWorldRevision=\([0-9][0-9]*\)$/\1/p' "$log")"
        obs_cr="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDirectoryConvRevision=\([0-9][0-9]*\)$/\1/p' "$log")"
        obs_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDirectoryMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDirectoryDb=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$directory_pid" =~ ^[1-9][0-9]*$ && "$directory_pid" != "$previous_pid" && "$obs_wr" =~ ^[1-9][0-9]*$ && "$obs_cr" =~ ^[1-9][0-9]*$ && "$obs_message" =~ ^[0-9a-f-]{36}$ && "$obs_db" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryDirectoryCold=$directory_cold" "$log"
        if [[ "$directory_cold" == true ]]; then
            [[ "$directory_wr" == "$obs_wr" && "$directory_cr" == "$obs_cr" && "$directory_message" == "$obs_message" && "$directory_db" == "$obs_db" ]]
        else
            [[ "$directory_db" != "$obs_db" ]]
        fi
        directory_wr="$obs_wr"; directory_cr="$obs_cr"; directory_message="$obs_message"; directory_db="$obs_db"; previous_pid="$directory_pid"
    done
    restored_group_world=none; restored_group_conv=none; restored_group_source=none; restored_group_r1=none; restored_group_r2=none
    restored_life_actor=none restored_life_binding_rev=none restored_life_grant_rev=none restored_life_attempt=none restored_life_turn=none restored_life_digest=none restored_revision_message=none restored_revision_digest=none restored_policy_source=none restored_policy_reply=none restored_policy_revision=0 restored_policy_digest=none
    for restored_group_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-repeat-group-$restored_group_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryRepeatGroupProviderAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RepeatRestoreHead "$repeat_head" -e p7FreshRotationDirection "$rotation_direction" -e p7DirectoryPriorDb "$directory_db" -e p7RestoredGroupCold "$restored_group_cold" -e p7RestoredGroupWorld "$restored_group_world" -e p7RestoredGroupConversation "$restored_group_conv" -e p7RestoredGroupSource "$restored_group_source" -e p7RestoredGroupReply1 "$restored_group_r1" -e p7RestoredGroupReply2 "$restored_group_r2" -e p7RestoredLifeActor "$restored_life_actor" -e p7RestoredLifeBindingRevision "$restored_life_binding_rev" -e p7RestoredLifeGrantRevision "$restored_life_grant_rev" -e p7RestoredLifeAttempt "$restored_life_attempt" -e p7RestoredLifeTurn "$restored_life_turn" -e p7RestoredLifeDigest "$restored_life_digest" -e p7RestoredRevisionMessage "$restored_revision_message" -e p7RestoredRevisionDigest "$restored_revision_digest" -e p7RestoredPolicySource "$restored_policy_source" -e p7RestoredPolicyReply "$restored_policy_reply" -e p7RestoredPolicyRevision "$restored_policy_revision" -e p7RestoredPolicyDigest "$restored_policy_digest"
        obs_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupPid=\([0-9]*\)$/\1/p' "$log")"
        obs_world="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupWorld=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_conv="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupConversation=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupSource=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_r1="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupReply1=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
        obs_r2="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupReply2=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
        obs_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupDb=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$obs_pid" =~ ^[1-9][0-9]*$ && "$obs_pid" != "$previous_pid" && "$obs_world" =~ ^[0-9a-f-]{36}$ && "$obs_conv" =~ ^[0-9a-f-]{36}$ && "$obs_source" =~ ^[0-9a-f-]{36}$ && "$obs_r1" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_r2" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_r1" != "$obs_r2" && "$obs_db" =~ ^[0-9a-f]{64}$ ]]
        obs_life_actor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeActor=\(.*\)$/\1/p' "$log")"
        obs_life_binding_rev="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeBindingRevision=\(.*\)$/\1/p' "$log")"
        obs_life_grant_rev="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeGrantRevision=\(.*\)$/\1/p' "$log")"
        obs_life_attempt="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeAttempt=\(.*\)$/\1/p' "$log")"
        obs_life_turn="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeTurn=\(.*\)$/\1/p' "$log")"
        obs_life_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeDigest=\(.*\)$/\1/p' "$log")"
        [[ "$obs_life_actor" =~ ^[0-9a-f-]{36}$ && "$obs_life_binding_rev" =~ ^[1-9][0-9]*$ && "$obs_life_grant_rev" =~ ^1$ && "$obs_life_attempt" =~ ^attempt-[0-9a-f-]{36}$ && "$obs_life_turn" =~ ^reminder-[0-9a-f-]{36}$ && "$obs_life_digest" =~ ^[0-9a-f]{64}$ ]]
        obs_revision_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredRevisionMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_revision_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredRevisionDigest=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$obs_revision_message" =~ ^[0-9a-f-]{36}$ && "$obs_revision_digest" =~ ^[0-9a-f]{64}$ ]]
        obs_policy_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicySource=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_policy_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicyReply=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
        obs_policy_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicyRevision=\([0-9]*\)$/\1/p' "$log")"
        obs_policy_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicyDigest=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$obs_policy_source" =~ ^[0-9a-f-]{36}$ && "$obs_policy_reply" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_policy_revision" =~ ^[1-9][0-9]*$ && "$obs_policy_digest" =~ ^[0-9a-f]{64}$ && "$obs_policy_reply" != "$obs_r1" && "$obs_policy_reply" != "$obs_r2" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRestoredLifeExact=true" "$log"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRestoredLifeCold=$restored_group_cold" "$log"
        if [[ "$restored_group_cold" == true ]]; then [[ "$restored_group_world" == "$obs_world" && "$restored_group_conv" == "$obs_conv" && "$restored_group_source" == "$obs_source" && "$restored_group_r1" == "$obs_r1" && "$restored_group_r2" == "$obs_r2" && "$directory_db" == "$obs_db" && "$restored_life_actor" == "$obs_life_actor" && "$restored_life_binding_rev" == "$obs_life_binding_rev" && "$restored_life_grant_rev" == "$obs_life_grant_rev" && "$restored_life_attempt" == "$obs_life_attempt" && "$restored_life_turn" == "$obs_life_turn" && "$restored_life_digest" == "$obs_life_digest" && "$restored_revision_message" == "$obs_revision_message" && "$restored_revision_digest" == "$obs_revision_digest" && "$restored_policy_source" == "$obs_policy_source" && "$restored_policy_reply" == "$obs_policy_reply" && "$restored_policy_revision" == "$obs_policy_revision" && "$restored_policy_digest" == "$obs_policy_digest" ]]; fi
        restored_life_actor="$obs_life_actor"; restored_life_binding_rev="$obs_life_binding_rev"; restored_life_grant_rev="$obs_life_grant_rev"; restored_life_attempt="$obs_life_attempt"; restored_life_turn="$obs_life_turn"; restored_life_digest="$obs_life_digest"; restored_revision_message="$obs_revision_message"; restored_revision_digest="$obs_revision_digest"; restored_policy_source="$obs_policy_source"; restored_policy_reply="$obs_policy_reply"; restored_policy_revision="$obs_policy_revision"; restored_policy_digest="$obs_policy_digest"
        previous_pid="$obs_pid"; restored_group_world="$obs_world"; restored_group_conv="$obs_conv"; restored_group_source="$obs_source"; restored_group_r1="$obs_r1"; restored_group_r2="$obs_r2"; directory_db="$obs_db"
    done
    run_lifecycle_saf_card "$previous_pid" "$directory_db" repeat false "$rotation_direction" "$scenario"
    previous_pid="$lifecycle_card_final_pid";directory_db="$lifecycle_card_final_db"

}

if [[ "$suite" != legacy ]]; then
run_case unfinishedEnrollmentBlocksOrdinaryWritesBeforeAnyHeadExists "$results/setup.txt"
grep -Eq '^INSTRUMENTATION_STATUS: ordinarySealedCandidateStaged=[1-9][0-9]*$' "$results/setup.txt"
pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFenceSetupPid=\([0-9][0-9]*\)$/\1/p' "$results/setup.txt")"
[[ "$pid" =~ ^[1-9][0-9]*$ ]]
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
run_case coldOrdinaryProcessRefusesPendingEnrollmentWithoutHead "$results/cold.txt" -e p7PriorFixturePid "$pid"
grep -Eq '^INSTRUMENTATION_STATUS: ordinarySealedCandidateColdReadback=[1-9][0-9]*$' "$results/cold.txt"
cold="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFenceColdPid=\([0-9][0-9]*\)$/\1/p' "$results/cold.txt")"
[[ "$cold" =~ ^[1-9][0-9]*$ && "$cold" != "$pid" ]]

# Real native user confirmation path, separate from direct historical staging.
if [[ "$suite" == fresh-initial || "$suite" == all ]];then
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
    enrollment_prior="$cold";enrollment_head=none;enrollment_db=none
    for enrollment_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/native-ui-enrollment-$enrollment_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryAppNativeEnrollmentDoubleConfirmationAndCold "$log" -e p7PriorFixturePid "$enrollment_prior" -e p7AppEnrollmentCold "$enrollment_cold" -e p7AppEnrollmentHead "$enrollment_head" -e p7AppEnrollmentDb "$enrollment_db"
        enrollment_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppEnrollmentUiPid=\([0-9]*\)$/\1/p' "$log")"
        new_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppEnrollmentHead=\([0-9a-f]*\)$/\1/p' "$log")"
        new_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppEnrollmentDb=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$enrollment_pid" =~ ^[1-9][0-9]*$ && "$enrollment_pid" != "$enrollment_prior" && "$new_head" =~ ^[0-9a-f]{64}$ && "$new_db" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAppEnrollmentCold=$enrollment_cold" "$log"
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAppEnrollmentVeto=true' "$log"
        if [[ "$enrollment_cold" == true ]];then [[ "$new_head" == "$enrollment_head" && "$new_db" == "$enrollment_db" ]];fi
        enrollment_prior="$enrollment_pid";enrollment_head="$new_head";enrollment_db="$new_db"
    done
    echo "P7_SIGNED_NATIVE_DOUBLE_CONFIRM_ENROLLMENT_COLD_VERIFIED"
    for activation_cold in false true;do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/native-ui-empty-activation-$activation_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryAppNativeEmptyActivationAndCold "$log" -e p7PriorFixturePid "$enrollment_prior" -e p7AppActivationCold "$activation_cold" -e p7AppActivationHead "$enrollment_head" -e p7AppActivationDb "$enrollment_db"
        activation_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppActivationPid=\([0-9]*\)$/\1/p' "$log")"
        activation_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppActivationHead=\([0-9a-f]*\)$/\1/p' "$log")"
        activation_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppActivationDb=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$activation_pid" =~ ^[1-9][0-9]*$ && "$activation_pid" != "$enrollment_prior" && "$activation_head" == "$enrollment_head" && "$activation_db" =~ ^[0-9a-f]{64}$ ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAppActivationCold=$activation_cold" "$log"
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAppActivationVeto=true' "$log"
        if [[ "$activation_cold" == true ]];then [[ "$activation_db" == "$enrollment_db" ]];fi
        enrollment_prior="$activation_pid";enrollment_db="$activation_db"
    done
    echo "P7_SIGNED_NATIVE_EMPTY_ACTIVATION_AND_COLD_VERIFIED"
fi

# Existing no-HEAD results remain in the log directory. Start each independent
# publication fixture from a cleared disposable emulator, never a user's device.
case "$suite" in
    fresh) fresh_scenarios=(normal pre-head-interrupt) ;;
    fresh-rollback|fresh-initial-rollback) fresh_scenarios=(pre-head-rollback) ;;
    fresh-initial|directory-create) fresh_scenarios=(pre-head-interrupt) ;;
    preset-seed|social-scene|social-scene-stale|summary-actual|summary-actual-stale|memory-actual|memory-actual-stale|due-foreground|contact-actual|contact-actual-revoked|contact-ui-granted|contact-ui-denied|postreply-auto|social-ui-actual|social-ui-zero|memory-review-adopt|memory-review-dismiss) fresh_scenarios=(pre-head-preset) ;;
    all) fresh_scenarios=(normal pre-head-interrupt pre-head-rollback pre-head-preset) ;;
esac
for scenario in "${fresh_scenarios[@]}"; do
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
    if [[ "$scenario" == normal ]]; then
        setup=ordinaryPublicationRehearsalRetainsWriteVeto
        setup_marker=ordinaryPublicationReadyVetoedPid
        cold_marker=ordinaryPublicationColdReadbackVetoPid
    else
        setup=ordinaryPublicationRehearsalInterruptsBeforeHead
        setup_marker=ordinaryPublicationInterruptedPid
        cold_marker=ordinaryPublicationInterruptedColdVetoPid
    fi
    run_case "$setup" "$results/publish-$scenario-setup.txt"
    publish_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $setup_marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/publish-$scenario-setup.txt")"
    [[ "$publish_pid" =~ ^[1-9][0-9]*$ ]]
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case ordinaryPublicationRehearsalColdReadback "$results/publish-$scenario-cold.txt"
    cold_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $cold_marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/publish-$scenario-cold.txt")"
    [[ "$cold_pid" =~ ^[1-9][0-9]*$ && "$cold_pid" != "$publish_pid" ]]
    if [[ "$scenario" != normal ]]; then
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPublicationAuthenticatedResumeVetoPid=$cold_pid" "$results/publish-$scenario-cold.txt"
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case ordinaryPublicationResumedThirdProcessReadback "$results/publish-$scenario-resumed.txt" -e p7PriorFixturePid "$cold_pid"
        resumed_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPublicationResumedThirdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/publish-$scenario-resumed.txt")"
        [[ "$resumed_pid" =~ ^[1-9][0-9]*$ && "$resumed_pid" != "$cold_pid" && "$resumed_pid" != "$publish_pid" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAuthenticatedEmptyConversationPid=$resumed_pid" "$results/publish-$scenario-resumed.txt"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryForegroundNativeSessionPid=$resumed_pid" "$results/publish-$scenario-resumed.txt"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryWriterPreparedVetoPid=$resumed_pid" "$results/publish-$scenario-resumed.txt"
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        if [[ "$scenario" == pre-head-preset ]]; then
            run_case ordinaryActivateEmptyForPreset "$results/preset-empty.txt" -e p7PriorFixturePid "$resumed_pid"
            empty_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPresetEmptyPid=\([0-9]*\)$/\1/p' "$results/preset-empty.txt")"
            [[ "$empty_pid" =~ ^[1-9][0-9]*$ && "$empty_pid" != "$resumed_pid" ]]
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryDefaultPresetSeedUi "$results/preset-seed.txt" -e p7PriorFixturePid "$empty_pid"
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPresetUiSeed=true" "$results/preset-seed.txt"
            seed_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPresetSeedPid=\([0-9]*\)$/\1/p' "$results/preset-seed.txt")"
            seed_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPresetSeedDigest=\([0-9a-f]*\)$/\1/p' "$results/preset-seed.txt")"
            seed_world="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPresetSeedWorld=\([a-z0-9-]*\)$/\1/p' "$results/preset-seed.txt")"
            seed_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPresetDb=\([0-9a-f]*\)$/\1/p' "$results/preset-seed.txt")"
            [[ "$seed_pid" =~ ^[1-9][0-9]*$ && "$seed_pid" != "$empty_pid" && "$seed_digest" =~ ^[0-9a-f]{64}$ && "$seed_world" =~ ^world-[0-9a-f]{32}$ && "$seed_db" =~ ^[0-9a-f]{64}$ ]]
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryDefaultPresetColdDirectory "$results/preset-cold.txt" -e p7PriorFixturePid "$seed_pid" -e p7PresetSeedDigest "$seed_digest" -e p7PresetSeedWorld "$seed_world" -e p7PresetDb "$seed_db"
            preset_cold_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPresetColdPid=\([0-9]*\)$/\1/p' "$results/preset-cold.txt")"
            [[ "$preset_cold_pid" =~ ^[1-9][0-9]*$ && "$preset_cold_pid" != "$seed_pid" && "$preset_cold_pid" != "$empty_pid" ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPresetColdDigest=$seed_digest" "$results/preset-cold.txt"
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPresetDb=$seed_db" "$results/preset-cold.txt"
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPresetExactUi=true" "$results/preset-cold.txt"
            echo "P7_SIGNED_DEFAULT_PRESET_COLD_VERIFIED"
            if [[ "$suite" == summary-actual || "$suite" == summary-actual-stale ]]; then
                summary_stale=false
                if [[ "$suite" == summary-actual-stale ]]; then summary_stale=true; fi
                previous_summary_pid="$preset_cold_pid"
                summary_db="$seed_db"
                summary_actor="" summary_conversation="" summary_prior_task="" summary_prior_memory="" summary_task="" summary_memory="" summary_changed=""
                for summary_cold in false true; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-actual-summary-$summary_cold.txt"
                    summary_args=()
                    if [[ "$summary_cold" == true ]]; then
                        summary_args=(-e p7ActualSummaryActor "$summary_actor" -e p7ActualSummaryConversation "$summary_conversation" -e p7ActualSummaryPriorTask "$summary_prior_task" -e p7ActualSummaryPriorMemory "$summary_prior_memory" -e p7ActualSummaryTask "$summary_task" -e p7ActualSummaryMemory "$summary_memory" -e p7ActualSummaryChanged "$summary_changed")
                    fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetActualSummaryStagesAndCold "$log" -e p7PriorFixturePid "$previous_summary_pid" -e p7PresetSeedWorld "$seed_world" -e p7ActualSummaryDb "$summary_db" -e p7ActualSummaryCold "$summary_cold" -e p7ActualSummaryStale "$summary_stale" "${summary_args[@]}"
                    next_summary_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryPid=\([0-9]*\)$/\1/p' "$log")"
                    next_summary_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_summary_actor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryActor=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_summary_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_summary_prior_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryPriorTask=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_summary_prior_memory="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryPriorMemory=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_summary_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryTask=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_summary_memory="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryMemory=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_summary_changed="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualSummaryChanged=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    [[ "$next_summary_pid" =~ ^[0-9]+$ && "$next_summary_pid" != "$previous_summary_pid" && "$next_summary_db" =~ ^[0-9a-f]{64}$ ]]
                    [[ -n "$next_summary_actor" && -n "$next_summary_conversation" && -n "$next_summary_prior_task" && -n "$next_summary_prior_memory" && -n "$next_summary_task" && -n "$next_summary_memory" && -n "$next_summary_changed" && "$next_summary_prior_task" != "$next_summary_task" ]]
                    if [[ "$summary_stale" == true ]]; then [[ "$next_summary_memory" == none && "$next_summary_changed" != none ]]; else [[ "$next_summary_memory" != none && "$next_summary_changed" == none ]]; fi
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActualSummaryCold=$summary_cold" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActualSummaryStale=$summary_stale" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActualSummaryVerified=true" "$log"
                    if [[ "$summary_cold" == true ]]; then
                        [[ "$next_summary_db" == "$summary_db" && "$next_summary_actor" == "$summary_actor" && "$next_summary_conversation" == "$summary_conversation" && "$next_summary_prior_task" == "$summary_prior_task" && "$next_summary_prior_memory" == "$summary_prior_memory" && "$next_summary_task" == "$summary_task" && "$next_summary_memory" == "$summary_memory" && "$next_summary_changed" == "$summary_changed" ]]
                    else
                        [[ "$next_summary_db" != "$summary_db" ]]
                    fi
                    previous_summary_pid="$next_summary_pid"
                    summary_db="$next_summary_db"
                    summary_actor="$next_summary_actor" summary_conversation="$next_summary_conversation"
                    summary_prior_task="$next_summary_prior_task" summary_prior_memory="$next_summary_prior_memory"
                    summary_task="$next_summary_task" summary_memory="$next_summary_memory" summary_changed="$next_summary_changed"
                done
                if [[ "$summary_stale" == true ]]; then echo "P7_SIGNED_ACTUAL_SUMMARY_SOURCE_REVISED_COLD_VERIFIED"; else echo "P7_SIGNED_ACTUAL_SUMMARY_STAGES_COLD_VERIFIED"; fi
                exit 0
            fi

            if [[ "$suite" == memory-actual || "$suite" == memory-actual-stale ]]; then
                memory_stale=false
                if [[ "$suite" == memory-actual-stale ]]; then memory_stale=true; fi
                previous_memory_pid="$preset_cold_pid"
                memory_db="$seed_db"
                memory_actor="" memory_conversation="" memory_prior_task="" memory_prior_memory="" memory_task="" memory_memory="" memory_changed=""
                for memory_cold in false true; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-actual-memory-$memory_cold.txt"
                    memory_args=()
                    if [[ "$memory_cold" == true ]]; then
                        memory_args=(-e p7ActualMemoryActor "$memory_actor" -e p7ActualMemoryConversation "$memory_conversation" -e p7ActualMemoryPriorTask "$memory_prior_task" -e p7ActualMemoryPriorMemory "$memory_prior_memory" -e p7ActualMemoryTask "$memory_task" -e p7ActualMemoryMemory "$memory_memory" -e p7ActualMemoryChanged "$memory_changed")
                    fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetActualMemoryStagesAndCold "$log" -e p7PriorFixturePid "$previous_memory_pid" -e p7PresetSeedWorld "$seed_world" -e p7ActualMemoryDb "$memory_db" -e p7ActualMemoryCold "$memory_cold" -e p7ActualMemoryStale "$memory_stale" "${memory_args[@]}"
                    next_memory_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryPid=\([0-9]*\)$/\1/p' "$log")"
                    next_memory_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_memory_actor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryActor=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_memory_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_memory_prior_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryPriorTask=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_memory_prior_memory="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryPriorMemory=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_memory_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryTask=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_memory_memory="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryMemory=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_memory_changed="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActualMemoryChanged=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    [[ "$next_memory_pid" =~ ^[0-9]+$ && "$next_memory_pid" != "$previous_memory_pid" && "$next_memory_db" =~ ^[0-9a-f]{64}$ ]]
                    [[ -n "$next_memory_actor" && -n "$next_memory_conversation" && -n "$next_memory_prior_task" && -n "$next_memory_prior_memory" && -n "$next_memory_task" && -n "$next_memory_memory" && -n "$next_memory_changed" && "$next_memory_prior_task" != "$next_memory_task" ]]
                    if [[ "$memory_stale" == true ]]; then [[ "$next_memory_memory" == none && "$next_memory_changed" != none ]]; else [[ "$next_memory_memory" != none && "$next_memory_changed" == none ]]; fi
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActualMemoryCold=$memory_cold" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActualMemoryStale=$memory_stale" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActualMemoryVerified=true" "$log"
                    if [[ "$memory_cold" == true ]]; then
                        [[ "$next_memory_db" == "$memory_db" && "$next_memory_actor" == "$memory_actor" && "$next_memory_conversation" == "$memory_conversation" && "$next_memory_prior_task" == "$memory_prior_task" && "$next_memory_prior_memory" == "$memory_prior_memory" && "$next_memory_task" == "$memory_task" && "$next_memory_memory" == "$memory_memory" && "$next_memory_changed" == "$memory_changed" ]]
                    else
                        [[ "$next_memory_db" != "$memory_db" ]]
                    fi
                    previous_memory_pid="$next_memory_pid"
                    memory_db="$next_memory_db"
                    memory_actor="$next_memory_actor" memory_conversation="$next_memory_conversation"
                    memory_prior_task="$next_memory_prior_task" memory_prior_memory="$next_memory_prior_memory"
                    memory_task="$next_memory_task" memory_memory="$next_memory_memory" memory_changed="$next_memory_changed"
                done
                if [[ "$memory_stale" == true ]]; then echo "P7_SIGNED_ACTUAL_MEMORY_SOURCE_REVISED_COLD_VERIFIED"; else echo "P7_SIGNED_ACTUAL_MEMORY_STAGES_COLD_VERIFIED"; fi
                exit 0
            fi

            if [[ "$suite" == social-ui-actual || "$suite" == social-ui-zero ]]; then
                social_zero=false; if [[ "$suite" == social-ui-zero ]]; then social_zero=true; fi
                front_pid="$preset_cold_pid" front_db="$seed_db" front_first="" front_second="" front_anchor="" front_rules="" front_window="" front_task="" front_conversation="" front_event=""
                front_pids="$preset_cold_pid"
                for front_phase in setup run read; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-social-foreground-$front_phase.txt"
                    front_args=()
                    if [[ "$front_phase" != setup ]]; then
                        front_args=(-e p7SocialFrontFirst "$front_first" -e p7SocialFrontSecond "$front_second" -e p7SocialFrontAnchor "$front_anchor" -e p7SocialFrontRules "$front_rules" -e p7SocialFrontWindow "$front_window" -e p7SocialFrontTask "$front_task" -e p7SocialFrontConversation "$front_conversation" -e p7SocialFrontEvent "$front_event")
                    fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetSocialForegroundAndCold "$log" -e p7PriorFixturePid "$front_pid" -e p7PresetSeedWorld "$seed_world" -e p7SocialFrontDb "$front_db" -e p7SocialFrontPhase "$front_phase" -e p7SocialFrontZero "$social_zero" "${front_args[@]}"
                    next_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontPid=\([0-9]*\)$/\1/p' "$log")"
                    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_first="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontFirst=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_second="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontSecond=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_anchor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontAnchor=\([0-9]*\)$/\1/p' "$log")"
                    next_rules="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontRules=\([0-9]*\)$/\1/p' "$log")"
                    next_window="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontWindow=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontTask=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_event="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialFrontEvent=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    [[ "$next_pid" =~ ^[1-9][0-9]*$ && " $front_pids " != *" $next_pid "* && "$next_db" =~ ^[0-9a-f]{64}$ && -n "$next_first" && -n "$next_second" && "$next_first" != "$next_second" && "$next_anchor" =~ ^[1-9][0-9]*$ ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinarySocialFrontPhase=$front_phase" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinarySocialFrontZero=$social_zero" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinarySocialFrontVerified=true" "$log"
                    if [[ "$front_phase" == setup ]]; then
                        [[ "$next_window" == none && "$next_rules" == 0 && "$next_task" == none && "$next_conversation" == none && "$next_event" == none && "$next_db" != "$front_db" ]]
                    else
                        [[ "$next_first" == "$front_first" && "$next_second" == "$front_second" && "$next_anchor" == "$front_anchor" && "$next_rules" =~ ^[1-9][0-9]*$ && -n "$next_window" && "$next_window" != none ]]
                        if [[ "$social_zero" == true ]]; then [[ "$next_task" == none && "$next_conversation" == none && "$next_event" == none ]];
                        else [[ -n "$next_task" && "$next_task" != none && -n "$next_conversation" && "$next_conversation" != none && -n "$next_event" && "$next_event" != none ]]; fi
                        if [[ "$front_phase" == read ]]; then
                            [[ "$next_db" == "$front_db" && "$next_rules" == "$front_rules" && "$next_window" == "$front_window" && "$next_task" == "$front_task" && "$next_conversation" == "$front_conversation" && "$next_event" == "$front_event" ]]
                        else [[ "$next_db" != "$front_db" ]]; fi
                    fi
                    front_pids="$front_pids $next_pid"; front_pid="$next_pid" front_db="$next_db" front_first="$next_first" front_second="$next_second" front_anchor="$next_anchor" front_rules="$next_rules" front_window="$next_window" front_task="$next_task" front_conversation="$next_conversation" front_event="$next_event"
                done
                if [[ "$social_zero" == true ]]; then echo "P7_SIGNED_SOCIAL_FOREGROUND_ZERO_PROVIDER_COLD_VERIFIED"; else echo "P7_SIGNED_SOCIAL_FOREGROUND_TWO_SPEAKER_COLD_VERIFIED"; fi
                exit 0
            fi

            if [[ "$suite" == postreply-auto || "$suite" == memory-review-adopt || "$suite" == memory-review-dismiss ]]; then
                post_pid="$preset_cold_pid" post_db="$seed_db" post_conversation="" post_actor="" post_source="" post_reply="" post_summary="" post_memory=""
                post_pids="$preset_cold_pid"
                for post_phase in seed reply read; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-postreply-auto-$post_phase.txt"
                    post_args=()
                    if [[ "$post_phase" != seed ]]; then
                        post_args=(-e p7PostReplyConversation "$post_conversation" -e p7PostReplyActor "$post_actor" -e p7PostReplySource "$post_source" -e p7PostReplyReply "$post_reply" -e p7PostReplySummary "$post_summary" -e p7PostReplyMemory "$post_memory")
                    fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetPostReplyOrganizersAndCold "$log" -e p7PriorFixturePid "$post_pid" -e p7PresetSeedWorld "$seed_world" -e p7PostReplyDb "$post_db" -e p7PostReplyPhase "$post_phase" "${post_args[@]}"
                    next_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplyPid=\([0-9]*\)$/\1/p' "$log")"
                    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplyDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplyConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_actor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplyActor=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplySource=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplyReply=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_summary="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplySummary=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_memory="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPostReplyMemory=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    [[ "$next_pid" =~ ^[1-9][0-9]*$ && " $post_pids " != *" $next_pid "* && "$next_db" =~ ^[0-9a-f]{64}$ && -n "$next_conversation" && -n "$next_actor" && -n "$next_source" ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPostReplyPhase=$post_phase" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPostReplyVerified=true" "$log"
                    if [[ "$post_phase" == seed ]]; then
                        [[ "$next_reply" == none && "$next_summary" == none && "$next_memory" == none && "$next_db" != "$post_db" ]]
                    else
                        [[ "$next_conversation" == "$post_conversation" && "$next_actor" == "$post_actor" && "$next_source" == "$post_source" ]]
                        [[ -n "$next_reply" && "$next_reply" != none && "$next_reply" != "$next_source" && -n "$next_summary" && "$next_summary" != none && -n "$next_memory" && "$next_memory" != none && "$next_summary" != "$next_memory" ]]
                        if [[ "$post_phase" == read ]]; then [[ "$next_db" == "$post_db" && "$next_reply" == "$post_reply" && "$next_summary" == "$post_summary" && "$next_memory" == "$post_memory" ]]; else [[ "$next_db" != "$post_db" ]]; fi
                    fi
                    post_pids="$post_pids $next_pid"; post_pid="$next_pid" post_db="$next_db" post_conversation="$next_conversation" post_actor="$next_actor" post_source="$next_source" post_reply="$next_reply" post_summary="$next_summary" post_memory="$next_memory"
                done
                echo "P7_SIGNED_POST_REPLY_AUTOMATIC_SUMMARY_AND_MEMORY_COLD_VERIFIED"
                if [[ "$suite" == postreply-auto ]]; then exit 0; fi
                memory_dismiss=false; if [[ "$suite" == memory-review-dismiss ]]; then memory_dismiss=true; fi
                review_pid="$post_pid" review_db="$post_db" review_id="" review_pids="$post_pids"
                for review_cold in false true; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-memory-review-$review_cold.txt"
                    review_args=()
                    if [[ "$review_cold" == true ]]; then review_args=(-e p7MemoryReviewId "$review_id"); fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetMemoryReviewAndCold "$log" -e p7PriorFixturePid "$review_pid" -e p7PresetSeedWorld "$seed_world" -e p7PostReplyConversation "$post_conversation" -e p7PostReplyActor "$post_actor" -e p7PostReplyMemory "$post_memory" -e p7MemoryReviewDb "$review_db" -e p7MemoryReviewCold "$review_cold" -e p7MemoryReviewDismiss "$memory_dismiss" "${review_args[@]}"
                    next_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMemoryReviewPid=\([0-9]*\)$/\1/p' "$log")"
                    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMemoryReviewDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_id="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMemoryReviewId=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    [[ "$next_pid" =~ ^[1-9][0-9]*$ && " $review_pids " != *" $next_pid "* && "$next_db" =~ ^[0-9a-f]{64}$ && -n "$next_id" ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryMemoryReviewCold=$review_cold" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryMemoryReviewDismiss=$memory_dismiss" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryMemoryReviewVerified=true" "$log"
                    if [[ "$review_cold" == true ]]; then [[ "$next_db" == "$review_db" && "$next_id" == "$review_id" ]]; else [[ "$next_db" != "$review_db" ]]; fi
                    review_pids="$review_pids $next_pid"; review_pid="$next_pid" review_db="$next_db" review_id="$next_id"
                done
                echo "P7_SIGNED_NATIVE_MEMORY_CANDIDATE_REVIEW_COLD_VERIFIED dismissed=$memory_dismiss"
                exit 0
            fi

            if [[ "$suite" == contact-actual || "$suite" == contact-actual-revoked || "$suite" == contact-ui-granted || "$suite" == contact-ui-denied ]]; then
                contact_revoked=false contact_ui=false contact_granted=false
                if [[ "$suite" == contact-actual-revoked ]]; then contact_revoked=true; fi
                if [[ "$suite" == contact-ui-granted || "$suite" == contact-ui-denied ]]; then
                    contact_ui=true
                    if [[ "$suite" == contact-ui-granted ]]; then
                        contact_granted=true; adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
                    else adb shell pm revoke "$app" android.permission.POST_NOTIFICATIONS; fi
                fi
                contact_pid="$preset_cold_pid" contact_db="$seed_db" contact_world="" contact_conversation="" contact_actor="" contact_owner="" contact_task="" contact_message="" contact_due=""
                contact_pids="$preset_cold_pid"
                for contact_phase in plan complete read; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-actual-contact-$contact_phase.txt"
                    contact_args=()
                    if [[ "$contact_phase" != plan ]]; then
                        contact_args=(-e p7ContactWorld "$contact_world" -e p7ContactConversation "$contact_conversation" -e p7ContactActor "$contact_actor" -e p7ContactOwner "$contact_owner" -e p7ContactTask "$contact_task" -e p7ContactMessage "$contact_message" -e p7ContactDue "$contact_due")
                    fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetActualContactAndCold "$log" -e p7PriorFixturePid "$contact_pid" -e p7PresetSeedWorld "$seed_world" -e p7ContactDb "$contact_db" -e p7ContactPhase "$contact_phase" -e p7ContactRevoked "$contact_revoked" -e p7ContactViaUi "$contact_ui" -e p7ContactGranted "$contact_granted" "${contact_args[@]}"
                    next_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualPid=\([0-9]*\)$/\1/p' "$log")"
                    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_world="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualWorld=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_actor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualActor=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_owner="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualOwner=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualTask=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualMessage=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_due="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactActualDue=\([0-9]*\)$/\1/p' "$log")"
                    [[ "$next_pid" =~ ^[1-9][0-9]*$ && " $contact_pids " != *" $next_pid "* && "$next_db" =~ ^[0-9a-f]{64}$ && "$next_due" =~ ^[1-9][0-9]*$ ]]
                    [[ -n "$next_world" && "$next_world" != "$seed_world" && -n "$next_conversation" && -n "$next_actor" && -n "$next_owner" && -n "$next_task" ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryContactActualPhase=$contact_phase" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryContactActualRevoked=$contact_revoked" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryContactActualVerified=true" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryContactActualViaUi=$contact_ui" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryContactActualGranted=$contact_granted" "$log"
                    if [[ "$contact_phase" == plan ]]; then
                        [[ "$next_message" == none && "$next_db" != "$contact_db" ]]
                    else
                        [[ "$next_world" == "$contact_world" && "$next_conversation" == "$contact_conversation" && "$next_actor" == "$contact_actor" && "$next_owner" == "$contact_owner" && "$next_task" == "$contact_task" && "$next_due" == "$contact_due" ]]
                        if [[ "$contact_revoked" == true ]]; then [[ "$next_message" == none ]]; else [[ -n "$next_message" && "$next_message" != none ]]; fi
                        if [[ "$contact_phase" == read ]]; then [[ "$next_db" == "$contact_db" && "$next_message" == "$contact_message" ]]; else [[ "$next_db" != "$contact_db" ]]; fi
                    fi
                    contact_pids="$contact_pids $next_pid"; contact_pid="$next_pid" contact_db="$next_db" contact_world="$next_world" contact_conversation="$next_conversation" contact_actor="$next_actor" contact_owner="$next_owner" contact_task="$next_task" contact_message="$next_message" contact_due="$next_due"
                done
                if [[ "$contact_ui" == true ]]; then echo "P7_SIGNED_ACTUAL_CONTACT_FOREGROUND_OS_NOTIFICATION_COLD_VERIFIED granted=$contact_granted";
                elif [[ "$contact_revoked" == true ]]; then echo "P7_SIGNED_ACTUAL_CONTACT_REVOKED_COLD_VERIFIED"; else echo "P7_SIGNED_ACTUAL_CONTACT_COLD_VERIFIED"; fi
                exit 0
            fi

            if [[ "$suite" == due-foreground ]]; then
                due_pid="$preset_cold_pid" due_db="$seed_db" due_at="" due_digest=""
                due_other_world="" due_first_conversation="" due_other_conversation="" due_first_source="" due_other_source="" due_first_reply="" due_other_reply=""
                for due_phase in seed resume read; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-offscreen-due-$due_phase.txt"
                    due_args=()
                    if [[ "$due_phase" != seed ]]; then
                        due_args=(-e p7DueAt "$due_at" -e p7DueDigest "$due_digest" -e p7DueOtherWorld "$due_other_world"
                          -e p7DueFirstConversation "$due_first_conversation" -e p7DueOtherConversation "$due_other_conversation"
                          -e p7DueFirstSource "$due_first_source" -e p7DueOtherSource "$due_other_source"
                          -e p7DueFirstReply "$due_first_reply" -e p7DueOtherReply "$due_other_reply")
                    fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetOffscreenDeferredDueAndCold "$log" -e p7PriorFixturePid "$due_pid" -e p7PresetSeedWorld "$seed_world" -e p7DueDb "$due_db" -e p7DuePhase "$due_phase" "${due_args[@]}"
                    next_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDuePid=\([0-9]*\)$/\1/p' "$log")"
                    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_at="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueAt=\([0-9]*\)$/\1/p' "$log")"
                    next_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_other_world="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueOtherWorld=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_first_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueFirstConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_other_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueOtherConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_first_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueFirstSource=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_other_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueOtherSource=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_first_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueFirstReply=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_other_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDueOtherReply=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    [[ "$next_pid" =~ ^[1-9][0-9]*$ && "$next_pid" != "$due_pid" && "$next_db" =~ ^[0-9a-f]{64}$ && "$next_digest" =~ ^[0-9a-f]{64}$ && "$next_at" =~ ^[1-9][0-9]*$ ]]
                    [[ -n "$next_other_world" && "$next_other_world" != "$seed_world" && -n "$next_first_conversation" && -n "$next_other_conversation" && "$next_first_conversation" != "$next_other_conversation" && -n "$next_first_source" && -n "$next_other_source" && "$next_first_source" != "$next_other_source" ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryDuePhase=$due_phase" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryDueVerified=true" "$log"
                    if [[ "$due_phase" == seed ]]; then
                        [[ "$next_first_reply" == none && "$next_other_reply" == none && "$next_db" != "$due_db" ]]
                    else
                        [[ "$next_other_world" == "$due_other_world" && "$next_first_conversation" == "$due_first_conversation" && "$next_other_conversation" == "$due_other_conversation" && "$next_first_source" == "$due_first_source" && "$next_other_source" == "$due_other_source" && "$next_at" == "$due_at" ]]
                        [[ -n "$next_first_reply" && -n "$next_other_reply" && "$next_first_reply" != none && "$next_other_reply" != none && "$next_first_reply" != "$next_other_reply" ]]
                        if [[ "$due_phase" == read ]]; then
                            [[ "$next_db" == "$due_db" && "$next_digest" == "$due_digest" && "$next_first_reply" == "$due_first_reply" && "$next_other_reply" == "$due_other_reply" ]]
                        else [[ "$next_db" != "$due_db" ]]; fi
                    fi
                    due_pid="$next_pid" due_db="$next_db" due_at="$next_at" due_digest="$next_digest"
                    due_other_world="$next_other_world" due_first_conversation="$next_first_conversation" due_other_conversation="$next_other_conversation"
                    due_first_source="$next_first_source" due_other_source="$next_other_source" due_first_reply="$next_first_reply" due_other_reply="$next_other_reply"
                done
                echo "P7_SIGNED_OFFSCREEN_DUE_TWO_WORLD_COLD_VERIFIED"
                exit 0
            fi

            if [[ "$suite" == social-scene || "$suite" == social-scene-stale ]]; then
                social_stale=false
                if [[ "$suite" == social-scene-stale ]]; then social_stale=true; fi
                previous_social_pid="$preset_cold_pid"
                social_db="$seed_db"
                social_task="" social_conversation="" social_event="" social_first="" social_second=""
                for social_cold in false true; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-social-$social_cold.txt"
                    social_args=()
                    if [[ "$social_cold" == true ]]; then
                        social_args=(-e p7SocialStageTask "$social_task" -e p7SocialStageConversation "$social_conversation" -e p7SocialStageEvent "$social_event" -e p7SocialStageFirst "$social_first" -e p7SocialStageSecond "$social_second")
                    fi
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetNativeSocialStagesAndCold "$log" -e p7PriorFixturePid "$previous_social_pid" -e p7PresetSeedWorld "$seed_world" -e p7SocialStageDb "$social_db" -e p7SocialStageCold "$social_cold" -e p7SocialStageStale "$social_stale" "${social_args[@]}"
                    next_social_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialStagePid=\([0-9]*\)$/\1/p' "$log")"
                    next_social_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialStageDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_social_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialStageTask=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_social_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialStageConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_social_event="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialStageEvent=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_social_first="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialStageFirst=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    next_social_second="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySocialStageSecond=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                    [[ "$next_social_pid" =~ ^[0-9]+$ && "$next_social_pid" != "$previous_social_pid" && "$next_social_db" =~ ^[0-9a-f]{64}$ ]]
                    [[ -n "$next_social_task" && -n "$next_social_conversation" && -n "$next_social_event" && -n "$next_social_first" && -n "$next_social_second" && "$next_social_first" != "$next_social_second" ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinarySocialStageCold=$social_cold" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinarySocialStageVerified=true" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinarySocialStageStale=$social_stale" "$log"
                    if [[ "$social_cold" == true ]]; then
                        [[ "$next_social_db" == "$social_db" && "$next_social_task" == "$social_task" && "$next_social_conversation" == "$social_conversation" && "$next_social_event" == "$social_event" && "$next_social_first" == "$social_first" && "$next_social_second" == "$social_second" ]]
                    else
                        [[ "$next_social_db" != "$social_db" ]]
                    fi
                    previous_social_pid="$next_social_pid"
                    social_db="$next_social_db"
                    social_task="$next_social_task"
                    social_conversation="$next_social_conversation"
                    social_event="$next_social_event"
                    social_first="$next_social_first"
                    social_second="$next_social_second"
                done
                if [[ "$social_stale" == true ]]; then
                    echo "P7_SIGNED_NATIVE_SOCIAL_STALE_FAILURE_COLD_VERIFIED"
                else
                    echo "P7_SIGNED_NATIVE_SOCIAL_STAGES_COLD_VERIFIED"
                fi
                exit 0
            fi

            previous_activity_pid="$preset_cold_pid"
            activity_db="$seed_db"
            activity_actor=""
            for activity_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-activity-$activity_cold.txt"
                activity_args=()
                if [[ "$activity_cold" == true ]]; then activity_args=(-e p7ActivityControlActor "$activity_actor"); fi
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetActivityControlsUiAndCold "$log" -e p7PriorFixturePid "$previous_activity_pid" -e p7PresetSeedWorld "$seed_world" -e p7ActivityControlCold "$activity_cold" -e p7ActivityControlDb "$activity_db" "${activity_args[@]}"
                next_activity_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityControlPid=\([0-9]*\)$/\1/p' "$log")"
                next_activity_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityControlDb=\([0-9a-f]*\)$/\1/p' "$log")"
                next_activity_actor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityControlActor=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                [[ "$next_activity_pid" =~ ^[1-9][0-9]*$ && "$next_activity_pid" != "$previous_activity_pid" && "$next_activity_db" =~ ^[0-9a-f]{64}$ && -n "$next_activity_actor" ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActivityControlCold=$activity_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActivityControlVerified=true" "$log"
                if [[ "$activity_cold" == true ]]; then
                    [[ "$next_activity_db" == "$activity_db" && "$next_activity_actor" == "$activity_actor" ]]
                else
                    [[ "$next_activity_db" != "$activity_db" ]]
                fi
                previous_activity_pid="$next_activity_pid";activity_db="$next_activity_db";activity_actor="$next_activity_actor"
            done
            echo "P7_SIGNED_PRESET_ACTIVITY_CONTROL_COLD_VERIFIED"
            previous_schedule_pid="$previous_activity_pid"
            schedule_db="$activity_db"
            schedule_id=""
            for schedule_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-schedule-$schedule_cold.txt"
                schedule_args=()
                if [[ "$schedule_cold" == true ]]; then schedule_args=(-e p7VirtualScheduleId "$schedule_id"); fi
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetVirtualScheduleUiAndCold "$log" -e p7PriorFixturePid "$previous_schedule_pid" -e p7PresetSeedWorld "$seed_world" -e p7ActivityControlActor "$activity_actor" -e p7VirtualScheduleCold "$schedule_cold" -e p7VirtualScheduleDb "$schedule_db" "${schedule_args[@]}"
                next_schedule_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryVirtualSchedulePid=\([0-9]*\)$/\1/p' "$log")"
                next_schedule_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryVirtualScheduleDb=\([0-9a-f]*\)$/\1/p' "$log")"
                next_schedule_id="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryVirtualScheduleId=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                [[ "$next_schedule_pid" =~ ^[1-9][0-9]*$ && "$next_schedule_pid" != "$previous_schedule_pid" && "$next_schedule_db" =~ ^[0-9a-f]{64}$ && -n "$next_schedule_id" ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryVirtualScheduleCold=$schedule_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryVirtualScheduleVerified=true" "$log"
                if [[ "$schedule_cold" == true ]]; then
                    [[ "$next_schedule_db" == "$schedule_db" && "$next_schedule_id" == "$schedule_id" ]]
                else
                    [[ "$next_schedule_db" != "$schedule_db" ]]
                fi
                previous_schedule_pid="$next_schedule_pid";schedule_db="$next_schedule_db";schedule_id="$next_schedule_id"
            done
            echo "P7_SIGNED_PRESET_VIRTUAL_SCHEDULE_COLD_VERIFIED"
            previous_policy_pid="$previous_schedule_pid"
            policy_db="$schedule_db"
            for policy_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-policy-$policy_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetWorldPolicyUiAndCold "$log" -e p7PriorFixturePid "$previous_policy_pid" -e p7PresetSeedWorld "$seed_world" -e p7ActivityControlActor "$activity_actor" -e p7VirtualScheduleId "$schedule_id" -e p7WorldPolicyCold "$policy_cold" -e p7WorldPolicyDb "$policy_db"
                next_policy_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryWorldPolicyPid=\([0-9]*\)$/\1/p' "$log")"
                next_policy_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryWorldPolicyDb=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$next_policy_pid" =~ ^[1-9][0-9]*$ && "$next_policy_pid" != "$previous_policy_pid" && "$next_policy_db" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryWorldPolicyCold=$policy_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryWorldPolicyVerified=true" "$log"
                if [[ "$policy_cold" == true ]]; then [[ "$next_policy_db" == "$policy_db" ]]; else [[ "$next_policy_db" != "$policy_db" ]]; fi
                previous_policy_pid="$next_policy_pid";policy_db="$next_policy_db"
            done
            echo "P7_SIGNED_PRESET_WORLD_POLICY_COLD_VERIFIED"
            previous_manual_pid="$previous_policy_pid"
            manual_db="$policy_db"
            manual_anchor="";manual_watermark="";manual_events="";manual_skipped=""
            for manual_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-manual-window-$manual_cold.txt"
                manual_args=()
                if [[ "$manual_cold" == true ]]; then manual_args=(-e p7ManualWindowAnchor "$manual_anchor" -e p7ManualWindowWatermark "$manual_watermark" -e p7ManualWindowEvents "$manual_events" -e p7ManualWindowSkipped "$manual_skipped"); fi
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetManualWindowUiAndCold "$log" -e p7PriorFixturePid "$previous_manual_pid" -e p7PresetSeedWorld "$seed_world" -e p7ActivityControlActor "$activity_actor" -e p7VirtualScheduleId "$schedule_id" -e p7ManualWindowCold "$manual_cold" -e p7ManualWindowDb "$manual_db" "${manual_args[@]}"
                next_manual_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryManualWindowPid=\([0-9]*\)$/\1/p' "$log")"
                next_manual_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryManualWindowDb=\([0-9a-f]*\)$/\1/p' "$log")"
                next_manual_anchor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryManualWindowAnchor=\([0-9]*\)$/\1/p' "$log")"
                next_manual_watermark="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryManualWindowWatermark=\([0-9]*\)$/\1/p' "$log")"
                next_manual_events="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryManualWindowEvents=\([0-9]*\)$/\1/p' "$log")"
                next_manual_skipped="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryManualWindowSkipped=\([0-9]*\)$/\1/p' "$log")"
                [[ "$next_manual_pid" =~ ^[1-9][0-9]*$ && "$next_manual_pid" != "$previous_manual_pid" && "$next_manual_db" =~ ^[0-9a-f]{64}$ ]]
                [[ "$next_manual_anchor" =~ ^[0-9]+$ && "$next_manual_watermark" =~ ^[0-9]+$ && "$next_manual_events" =~ ^[0-9]+$ && "$next_manual_skipped" =~ ^[0-9]+$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryManualWindowCold=$manual_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryManualWindowVerified=true" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryWorldActivityUiVerified=true" "$log"
                if [[ "$manual_cold" == true ]]; then
                    [[ "$next_manual_db" == "$manual_db" && "$next_manual_anchor" == "$manual_anchor" && "$next_manual_watermark" == "$manual_watermark" && "$next_manual_events" == "$manual_events" && "$next_manual_skipped" == "$manual_skipped" ]]
                else [[ "$next_manual_db" != "$manual_db" ]]; fi
                previous_manual_pid="$next_manual_pid";manual_db="$next_manual_db";manual_anchor="$next_manual_anchor";manual_watermark="$next_manual_watermark";manual_events="$next_manual_events";manual_skipped="$next_manual_skipped"
            done
            echo "P7_SIGNED_PRESET_MANUAL_WINDOW_COLD_VERIFIED"
            previous_review_pid="$previous_manual_pid";review_db="$manual_db"
            review_event="";review_revision="";review_replacement="";review_others=""
            for review_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-event-review-$review_cold.txt"
                review_args=()
                if [[ "$review_cold" == true ]]; then review_args=(-e p7EventReviewEvent "$review_event" -e p7EventReviewRevision "$review_revision" -e p7EventReviewReplacement "$review_replacement" -e p7EventReviewOthers "$review_others"); fi
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetEventReviewUiAndCold "$log" -e p7PriorFixturePid "$previous_review_pid" -e p7PresetSeedWorld "$seed_world" -e p7EventReviewCold "$review_cold" -e p7EventReviewDb "$review_db" -e p7EventReviewOriginalEvents "$manual_events" "${review_args[@]}"
                next_review_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryEventReviewPid=\([0-9]*\)$/\1/p' "$log")"
                next_review_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryEventReviewDb=\([0-9a-f]*\)$/\1/p' "$log")"
                next_review_event="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryEventReviewEvent=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                next_review_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryEventReviewRevision=\([0-9]*\)$/\1/p' "$log")"
                next_review_replacement="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryEventReviewReplacement=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                next_review_others="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryEventReviewOthers=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$next_review_pid" =~ ^[1-9][0-9]*$ && "$next_review_pid" != "$previous_review_pid" && "$next_review_db" =~ ^[0-9a-f]{64}$ ]]
                [[ "$next_review_event" =~ ^manual-window-[0-9a-f-]{36}-[0-9]+$ && "$next_review_replacement" =~ ^event-management-[0-9a-f-]{36}-[0-9]+$ && "$next_review_revision" =~ ^[1-9][0-9]*$ && "$next_review_others" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryEventReviewCold=$review_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryEventReviewVerified=true" "$log"
                if [[ "$review_cold" == true ]]; then
                    [[ "$next_review_db" == "$review_db" && "$next_review_event" == "$review_event" && "$next_review_revision" == "$review_revision" && "$next_review_replacement" == "$review_replacement" && "$next_review_others" == "$review_others" ]]
                else [[ "$next_review_db" != "$review_db" ]]; fi
                previous_review_pid="$next_review_pid";review_db="$next_review_db";review_event="$next_review_event";review_revision="$next_review_revision";review_replacement="$next_review_replacement";review_others="$next_review_others"
            done
            echo "P7_SIGNED_PRESET_EVENT_REVIEW_COLD_VERIFIED"
            previous_candidate_pid="$previous_review_pid";candidate_db="$review_db";candidate_effects=""
            for candidate_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-candidate-event-$candidate_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPresetCandidateConfirmationUiAndCold "$log" -e p7PriorFixturePid "$previous_candidate_pid" -e p7PresetSeedWorld "$seed_world" -e p7CandidateEventCold "$candidate_cold" -e p7CandidateEventDb "$candidate_db" -e p7CandidateEventId "$review_replacement" -e p7CandidateOldEvent "$review_event" -e p7CandidateEventOthers "$review_others" -e p7CandidateOriginalEvents "$manual_events"
                next_candidate_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCandidateEventPid=\([0-9]*\)$/\1/p' "$log")"
                next_candidate_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCandidateEventDb=\([0-9a-f]*\)$/\1/p' "$log")"
                next_candidate_id="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCandidateEventId=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                next_candidate_effects="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCandidateEventEffects=\([0-9]*\)$/\1/p' "$log")"
                next_candidate_others="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCandidateEventOthers=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$next_candidate_pid" =~ ^[1-9][0-9]*$ && "$next_candidate_pid" != "$previous_candidate_pid" && "$next_candidate_db" =~ ^[0-9a-f]{64}$ ]]
                [[ "$next_candidate_id" == "$review_replacement" && "$next_candidate_effects" =~ ^[12]$ && "$next_candidate_others" == "$review_others" ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryCandidateEventCold=$candidate_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryCandidateEventVerified=true" "$log"
                if [[ "$candidate_cold" == true ]]; then
                    [[ "$next_candidate_db" == "$candidate_db" && "$next_candidate_effects" == "$candidate_effects" ]]
                else [[ "$next_candidate_db" != "$candidate_db" ]]; fi
                previous_candidate_pid="$next_candidate_pid";candidate_db="$next_candidate_db";candidate_effects="$next_candidate_effects"
            done
            echo "P7_SIGNED_PRESET_CANDIDATE_CONFIRMATION_COLD_VERIFIED"






            if [[ "$suite" == preset-seed ]]; then
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-provider-credential.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryProviderCredentialTest run_case signedExistingProviderCredentialScope "$log" -e p7PriorFixturePid "$previous_candidate_pid" -e p7PresetSeedWorld "$seed_world" -e p7ProviderCredentialBeforeDb "$candidate_db"
                provider_credential_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryProviderCredentialPid=\([0-9]*\)$/\1/p' "$log")"
                [[ "$provider_credential_pid" =~ ^[1-9][0-9]*$ && "$provider_credential_pid" != "$previous_candidate_pid" ]]
                provider_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryProviderCredentialDb=\([0-9a-f]*\)$/\1/p' "$log")"
                provider_conversation="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryProviderConversation=\([a-zA-Z0-9._:-]*\)$/\1/p' "$log")"
                provider_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryProviderSource=\([a-zA-Z0-9._:-]*\)$/\1/p' "$log")"
                provider_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryProviderReply=\([a-zA-Z0-9._:-]*\)$/\1/p' "$log")"
                provider_attempt="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryProviderAttempt=\([a-zA-Z0-9._:-]*\)$/\1/p' "$log")"
                [[ "$provider_db" =~ ^[0-9a-f]{64}$ && "$provider_db" != "$candidate_db" && -n "$provider_conversation" && -n "$provider_source" && -n "$provider_reply" && "$provider_attempt" =~ ^attempt-[0-9a-f-]{36}$ ]]
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryProviderCredentialVerified=true' "$log"
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/preset-provider-exchange-cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryProviderCredentialTest run_case signedNativeProviderExchangeCold "$log" -e p7PriorFixturePid "$provider_credential_pid" -e p7PresetSeedWorld "$seed_world" -e p7ProviderCredentialBeforeDb "$provider_db" -e p7ProviderConversation "$provider_conversation" -e p7ProviderSource "$provider_source" -e p7ProviderReply "$provider_reply" -e p7ProviderAttempt "$provider_attempt"
                provider_cold_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryProviderCredentialPid=\([0-9]*\)$/\1/p' "$log")"
                [[ "$provider_cold_pid" =~ ^[1-9][0-9]*$ && "$provider_cold_pid" != "$provider_credential_pid" ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryProviderCredentialDb=$provider_db" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryNativeProviderColdVerified=true' "$log"
                ui_source=none;ui_reply=none;ui_db="$provider_db";ui_prior="$provider_cold_pid"
                for ui_cold in false true; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    log="$results/preset-native-provider-ui-$ui_cold.txt"
                    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinarySignedNativeProviderUiAndCold "$log" -e p7PriorFixturePid "$ui_prior" -e p7PresetSeedWorld "$seed_world" -e p7ProviderConversation "$provider_conversation" -e p7NativeProviderUiCold "$ui_cold" -e p7NativeProviderUiBeforeDb "$ui_db" -e p7NativeProviderUiSource "$ui_source" -e p7NativeProviderUiReply "$ui_reply"
                    ui_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeProviderUiPid=\([0-9]*\)$/\1/p' "$log")"
                    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeProviderUiDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    next_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeProviderUiSource=\([0-9a-f-]*\)$/\1/p' "$log")"
                    next_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeProviderUiReply=\(message-batch-[0-9a-f-]*-0\)$/\1/p' "$log")"
                    [[ "$ui_pid" =~ ^[1-9][0-9]*$ && "$ui_pid" != "$ui_prior" && "$next_db" =~ ^[0-9a-f]{64}$ && "$next_source" =~ ^[0-9a-f-]{36}$ && "$next_reply" =~ ^message-batch-[0-9a-f-]{36}-0$ ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNativeProviderUiCold=$ui_cold" "$log"
                    if [[ "$ui_cold" == true ]];then
                        [[ "$ui_db" == "$next_db" && "$ui_source" == "$next_source" && "$ui_reply" == "$next_reply" ]]
                        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryNativeProviderUiUsageVerified=true' "$log"
                    else
                        [[ "$ui_db" != "$next_db" ]]
                    fi
                    ui_prior="$ui_pid";ui_db="$next_db";ui_source="$next_source";ui_reply="$next_reply"
                done
                exit 0
            fi
            continue
        fi
        run_case ordinaryWriterPreparationFourthProcessRefusalAndReadback "$results/publish-$scenario-writer-prepared.txt" -e p7PriorFixturePid "$resumed_pid"
        writer_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryWriterPreparationColdVetoPid=\([0-9][0-9]*\)$/\1/p' "$results/publish-$scenario-writer-prepared.txt")"
        [[ "$writer_pid" =~ ^[1-9][0-9]*$ && "$writer_pid" != "$resumed_pid" && "$writer_pid" != "$cold_pid" && "$writer_pid" != "$publish_pid" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActiveNativeTurnWrittenPid=$writer_pid" "$results/publish-$scenario-writer-prepared.txt"
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case ordinaryActiveNativeTurnColdReadback "$results/publish-$scenario-writer-cold.txt" -e p7PriorFixturePid "$writer_pid"
        active_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActiveNativeTurnColdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/publish-$scenario-writer-cold.txt")"
        [[ "$active_pid" =~ ^[1-9][0-9]*$ && "$active_pid" != "$writer_pid" && "$active_pid" != "$resumed_pid" && "$active_pid" != "$cold_pid" && "$active_pid" != "$publish_pid" ]]
        # Fresh installation, not a migrated legacy dataset. Reuse one native
        # authenticated worker for read/send/read; independently reopen after death.
        previous_pid="$active_pid"
        command_id="none"
        for fresh_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-command-$fresh_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryFreshCommandSessionTest run_case commandSessionAcrossColdProcess "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshCommandCold "$fresh_cold" -e p7FreshCommandMessageId "$command_id"
            command_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshCommandSessionPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_id="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshCommandMessageId=\([0-9a-f-]*\)$/\1/p' "$log")"
            [[ "$command_pid" =~ ^[1-9][0-9]*$ && "$command_pid" != "$previous_pid" && "$observed_id" =~ ^[0-9a-f-]{36}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshCommandCold=$fresh_cold" "$log"
            if [[ "$fresh_cold" == true ]]; then [[ "$command_id" == "$observed_id" ]]; else command_id="$observed_id"; fi
            previous_pid="$command_pid"
        done
        fresh_ui_id="none"
        for fresh_ui_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-ui-$fresh_ui_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshGenerationChatUiRoundTrip "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshUiCold "$fresh_ui_cold" -e p7FreshUiMessageId "$fresh_ui_id"
            fresh_ui_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_ui_id="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshUiMessageId=\([0-9a-f-]*\)$/\1/p' "$log")"
            [[ "$fresh_ui_pid" =~ ^[1-9][0-9]*$ && "$fresh_ui_pid" != "$previous_pid" && "$observed_ui_id" =~ ^[0-9a-f-]{36}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshUiCold=$fresh_ui_cold" "$log"
            if [[ "$fresh_ui_cold" == true ]]; then [[ "$fresh_ui_id" == "$observed_ui_id" ]]; else fresh_ui_id="$observed_ui_id"; fi
            previous_pid="$fresh_ui_pid"
        done
        # Independent shorter business lane: actual fresh native enrollment, then
        # create and cold reopen a new world. It doesn't repeat backup/rotation.
        if [[ "$suite" == directory-create ]]; then
            new_world="none"
            new_world_db="none"
            for new_world_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/create-world-$new_world_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshCreateWorldAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshUiMessageId "$fresh_ui_id" -e p7CreateWorldCold "$new_world_cold" -e p7CreateWorldId "$new_world" -e p7CreateWorldDb "$new_world_db"
                world_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCreateWorldPid=\([0-9][0-9]*\)$/\1/p' "$log")"
                observed_world="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCreateWorldId=\([0-9a-f-]*\)$/\1/p' "$log")"
                observed_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCreateWorldDb=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$world_pid" =~ ^[1-9][0-9]*$ && "$world_pid" != "$previous_pid" && "$observed_world" =~ ^[0-9a-f-]{36}$ && "$observed_db" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryCreateWorldCold=$new_world_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryCreateWorldExistingMessage=$fresh_ui_id" "$log"
                if [[ "$new_world_cold" == true ]]; then [[ "$new_world" == "$observed_world" && "$new_world_db" == "$observed_db" ]]; fi
                new_world="$observed_world"; new_world_db="$observed_db"; previous_pid="$world_pid"
            done
            attach_conversation="none";attach_message="none";attach_reply="none";attach_db="$new_world_db"
            for attach_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/attach-card-$attach_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshAttachCardAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshUiMessageId "$fresh_ui_id" -e p7AttachCold "$attach_cold" -e p7AttachWorldId "$new_world" -e p7AttachBeforeDb "$attach_db" -e p7AttachConversation "$attach_conversation" -e p7AttachMessage "$attach_message" -e p7AttachReply "$attach_reply"
                attach_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAttachPid=\([0-9][0-9]*\)$/\1/p' "$log")"
                obs_conv="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAttachConversation=\([0-9a-f-]*\)$/\1/p' "$log")"
                obs_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAttachMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
                obs_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAttachReply=\([0-9a-f-]*\)$/\1/p' "$log")"
                obs_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAttachDb=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$attach_pid" =~ ^[1-9][0-9]*$ && "$attach_pid" != "$previous_pid" && "$obs_conv" =~ ^[0-9a-f-]{36}$ && "$obs_message" =~ ^[0-9a-f-]{36}$ && "$obs_reply" =~ ^[0-9a-f-]{36}$ && "$obs_db" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAttachCold=$attach_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAttachWorld=$new_world" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAttachOldMessage=$fresh_ui_id" "$log"
                if [[ "$attach_cold" == true ]]; then
                    [[ "$attach_conversation" == "$obs_conv" && "$attach_message" == "$obs_message" && "$attach_reply" == "$obs_reply" && "$attach_db" == "$obs_db" ]]
                fi
                attach_conversation="$obs_conv";attach_message="$obs_message";attach_reply="$obs_reply";attach_db="$obs_db";previous_pid="$attach_pid"
            done
            group_conv="none";group_message="none";group_db="$attach_db";group_plan="none"
            for group_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/create-group-$group_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshGroupAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshUiMessageId "$fresh_ui_id" -e p7AttachWorldId "$new_world" -e p7AttachConversation "$attach_conversation" -e p7AttachMessage "$attach_message" -e p7AttachReply "$attach_reply" -e p7GroupCold "$group_cold" -e p7GroupBeforeDb "$group_db" -e p7GroupConversation "$group_conv" -e p7GroupMessage "$group_message"
                group_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupPid=\([0-9][0-9]*\)$/\1/p' "$log")"
                obs_group="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupConversation=\([0-9a-f-]*\)$/\1/p' "$log")"
                obs_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
                obs_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_plan="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupPlan=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$obs_plan" =~ ^[0-9a-f]{64}$ ]]
                [[ "$group_pid" =~ ^[1-9][0-9]*$ && "$group_pid" != "$previous_pid" && "$obs_group" =~ ^[0-9a-f-]{36}$ && "$obs_message" =~ ^[0-9a-f-]{36}$ && "$obs_db" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryGroupCold=$group_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryGroupWorld=$new_world" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryGroupPrivateMessage=$attach_message" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryGroupOldMessage=$fresh_ui_id" "$log"
                if [[ "$group_cold" == true ]]; then [[ "$group_conv" == "$obs_group" && "$group_message" == "$obs_message" && "$group_db" == "$obs_db" && "$group_plan" == "$obs_plan" ]]; fi
                group_conv="$obs_group";group_message="$obs_message";group_db="$obs_db";group_plan="$obs_plan";previous_pid="$group_pid"
            done
            for role_mode in false true provider; do
            batch_source="none";batch_reply1="none";batch_reply2="none"
            for batch_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/group-batch-$role_mode-$batch_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryGroupBatchCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7GroupWorld "$new_world" -e p7GroupConversation "$group_conv" -e p7GroupBeforeDb "$group_db" -e p7GroupBatchCold "$batch_cold" -e p7GroupRoleMode "$role_mode" -e p7GroupBatchSource "$batch_source" -e p7GroupBatchReply1 "$batch_reply1" -e p7GroupBatchReply2 "$batch_reply2"
                batch_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBatchPid=\([0-9]*\)$/\1/p' "$log")"
                obs_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBatchSource=\([0-9a-f-]*\)$/\1/p' "$log")"
                obs_r1="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBatchReply1=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
                obs_r2="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBatchReply2=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
                obs_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBatchDb=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$batch_pid" =~ ^[1-9][0-9]*$ && "$batch_pid" != "$previous_pid" && "$obs_source" =~ ^[0-9a-f-]{36}$ && "$obs_r1" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_r2" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_r1" != "$obs_r2" && "$obs_db" =~ ^[0-9a-f]{64}$ ]]
                if [[ "$batch_cold" == true ]]; then [[ "$batch_source" == "$obs_source" && "$batch_reply1" == "$obs_r1" && "$batch_reply2" == "$obs_r2" && "$group_db" == "$obs_db" ]]; fi
                batch_source="$obs_source";batch_reply1="$obs_r1";batch_reply2="$obs_r2";group_db="$obs_db";previous_pid="$batch_pid"
            done
            done
            for partial_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/group-partial-$partial_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryPartialGroupColdRefusesReplay "$log" -e p7PriorFixturePid "$previous_pid" -e p7GroupWorld "$new_world" -e p7GroupConversation "$group_conv" -e p7GroupBeforeDb "$group_db" -e p7PartialGroupCold "$partial_cold"
                partial_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPartialGroupPid=\([0-9]*\)$/\1/p' "$log")"
                partial_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryPartialGroupDb=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$partial_pid" =~ ^[1-9][0-9]*$ && "$partial_pid" != "$previous_pid" && "$partial_db" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryPartialGroupCold=$partial_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryPartialGroupOneReplyAndUsage=true' "$log"
                if [[ "$partial_cold" == true ]]; then [[ "$partial_db" == "$group_db" ]]; fi
                group_db="$partial_db"; previous_pid="$partial_pid"
            done
            isolation_proof_args=();isolation_other=none;isolation_card=none;isolation_version=none
            for isolation_stage in seed read delete deleted-read; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/world-isolation-$isolation_stage.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeWorldIsolationAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7IsolationBeforeDb "$group_db" -e p7IsolationStage "$isolation_stage" -e p7IsolationWorld "$new_world" -e p7IsolationConversation "$attach_conversation" -e p7IsolationOtherSource "$fresh_ui_id" -e p7IsolationOtherDigest "$isolation_other" "${isolation_proof_args[@]}"
                isolation_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryIsolationPid=\([0-9]*\)$/\1/p' "$log")"
                isolation_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryIsolationDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_other="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryIsolationOtherDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_card="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryIsolationCard=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                obs_version="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryIsolationVersion=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                [[ "$isolation_pid" =~ ^[1-9][0-9]*$ && "$isolation_pid" != "$previous_pid" && "$isolation_db" =~ ^[0-9a-f]{64}$ && "$obs_other" =~ ^[0-9a-f]{64}$ && "$obs_card" =~ ^[A-Za-z0-9][A-Za-z0-9._:-]{0,119}$ && "$obs_version" =~ ^[A-Za-z0-9][A-Za-z0-9._:-]{0,119}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryIsolationStage=$isolation_stage" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryIsolationExact=true' "$log"
                observed_proof=()
                for key in ASource AMemory ARelationship AEvent BSource BMemory BRelationship BEvent; do
                    value="$(sed -n "s/^INSTRUMENTATION_STATUS: ordinaryIsolation$key=\([A-Za-z0-9._:-]*\)$/\1/p" "$log")"
                    [[ "$value" =~ ^[A-Za-z0-9][A-Za-z0-9._:-]{0,119}$ ]]
                    if [[ "$key" != *Relationship ]]; then [[ "$value" =~ ^isolation-[0-9a-f-]{36}-[0-9]+$ ]]; fi
                    observed_proof+=(-e "p7Isolation$key" "$value")
                done
                if [[ "$isolation_stage" != seed ]]; then
                    [[ "$obs_other" == "$isolation_other" && "$obs_card" == "$isolation_card" && "$obs_version" == "$isolation_version" && "${observed_proof[*]}" == "${isolation_proof_args[*]}" ]]
                fi
                if [[ "$isolation_stage" == read || "$isolation_stage" == deleted-read ]]; then [[ "$isolation_db" == "$group_db" ]]; else [[ "$isolation_db" != "$group_db" ]]; fi
                isolation_proof_args=("${observed_proof[@]}");isolation_other="$obs_other";isolation_card="$obs_card";isolation_version="$obs_version";group_db="$isolation_db";previous_pid="$isolation_pid"
            done
            # Real Android permission/OS platform proof, isolated synthetic
            # IDs only. The production adapter is compiled into the signed
            # test APK, not exposed as a renderer command or provider.
            # Exact-alarm and notification permissions are scoped to this
            # disposable emulator package; run both permission states.
            for notification_granted in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                if [[ "$notification_granted" == true ]]; then
                    adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
                    adb shell appops set "$app" SCHEDULE_EXACT_ALARM allow
                else
                    adb shell pm revoke "$app" android.permission.POST_NOTIFICATIONS
                fi
                log="$results/notification-platform-$notification_granted.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryNotificationPlatformTest run_case actualNotificationPermissionAndDelivery "$log" -e p7PriorFixturePid "$previous_pid" -e p7NotificationBeforeDb "$group_db" -e p7NotificationGranted "$notification_granted"
                notification_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNotificationPid=\([0-9]*\)$/\1/p' "$log")"
                [[ "$notification_pid" =~ ^[1-9][0-9]*$ && "$notification_pid" != "$previous_pid" ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNotificationDb=$group_db" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNotificationGranted=$notification_granted" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryNotificationActualPlatform=true' "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNotificationActualPosted=$notification_granted" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNotificationOtherPreserved=$notification_granted" "$log"
                previous_pid="$notification_pid"
            done
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            adb shell pm revoke "$app" android.permission.POST_NOTIFICATIONS
            adb shell appops set "$app" SCHEDULE_EXACT_ALARM default
            for card_large in false true; do
            card_id=none; card_version=none
            for card_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/card-import-$card_large-$card_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeCardImportCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7CardBeforeDb "$group_db" -e p7CardCold "$card_cold" -e p7CardLarge "$card_large" -e p7CardId "$card_id" -e p7CardVersion "$card_version"
                card_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCardPid=\([0-9]*\)$/\1/p' "$log")"
                card_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCardDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_card="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCardId=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_version="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryCardVersion=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                [[ "$card_pid" =~ ^[1-9][0-9]*$ && "$card_pid" != "$previous_pid" && "$card_db" =~ ^[0-9a-f]{64}$ && "$obs_card" != none && -n "$obs_card" && "$obs_version" != none && -n "$obs_version" ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryCardCold=$card_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryCardLarge=$card_large" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryCardExactSource=true' "$log"
                if [[ "$card_cold" == true ]]; then [[ "$card_db" == "$group_db" && "$obs_card" == "$card_id" && "$obs_version" == "$card_version" ]]; fi
                card_id="$obs_card";card_version="$obs_version";group_db="$card_db";previous_pid="$card_pid"
            done
            done
            for saf_card_mode in json png png-limit; do
            saf_card_png=false;saf_card_limit=false
            if [[ "$saf_card_mode" != json ]]; then saf_card_png=true; fi
            if [[ "$saf_card_mode" == png-limit ]]; then saf_card_limit=true; fi
            saf_card_id=none; saf_card_version=none
            for saf_card_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/card-saf-$saf_card_mode-$saf_card_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinarySafCardTest run_case ordinaryNativeSafCardCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7SafCardBeforeDb "$group_db" -e p7SafCardCold "$saf_card_cold" -e p7SafCardPng "$saf_card_png" -e p7SafCardLimit "$saf_card_limit" -e p7SafCardId "$saf_card_id" -e p7SafCardVersion "$saf_card_version"
                card_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardPid=\([0-9]*\)$/\1/p' "$log")"
                card_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_card="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardId=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_version="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySafCardVersion=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                [[ "$card_pid" =~ ^[1-9][0-9]*$ && "$card_pid" != "$previous_pid" && "$card_db" =~ ^[0-9a-f]{64}$ && "$obs_card" != none && -n "$obs_card" && "$obs_version" != none && -n "$obs_version" ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinarySafCardCold=$saf_card_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinarySafCardPng=$saf_card_png" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinarySafCardLimit=$saf_card_limit" "$log"
                if [[ "$saf_card_limit" == true ]]; then grep -Fxq 'INSTRUMENTATION_STATUS: ordinarySafCardBytes=8388608' "$log"; fi
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinarySafCardExactSource=true' "$log"
                if [[ "$saf_card_cold" == true ]]; then [[ "$card_db" == "$group_db" && "$obs_card" == "$saf_card_id" && "$obs_version" == "$saf_card_version" ]]; fi
                saf_card_id="$obs_card";saf_card_version="$obs_version";group_db="$card_db";previous_pid="$card_pid"
            done
            done
            for revision_delete in false true; do
            for revision_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/message-revision-$revision_delete-$revision_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeMessageRevisionCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RevisionBeforeDb "$group_db" -e p7RevisionCold "$revision_cold" -e p7RevisionDelete "$revision_delete" -e p7RevisionWorld "$new_world" -e p7RevisionConversation "$group_conv" -e p7RevisionSource "$batch_source" -e p7RevisionReply1 "$batch_reply1" -e p7RevisionReply2 "$batch_reply2" -e p7FreshUiMessageId "$fresh_ui_id"
                revision_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRevisionPid=\([0-9]*\)$/\1/p' "$log")"
                revision_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRevisionDb=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$revision_pid" =~ ^[1-9][0-9]*$ && "$revision_pid" != "$previous_pid" && "$revision_db" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRevisionCold=$revision_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRevisionDelete=$revision_delete" "$log"
                if [[ "$revision_delete" == true ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRevisionVersion=3' "$log"
                else
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRevisionVersion=2' "$log"
                fi
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRevisionReplyAudit=true' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRevisionUi=true' "$log"
                if [[ "$revision_cold" == true ]]; then [[ "$revision_db" == "$group_db" ]]; else [[ "$revision_db" != "$group_db" ]]; fi
                group_db="$revision_db";previous_pid="$revision_pid"
            done
            done
            summary_task=none; summary_prior=none
            for summary_success in false true; do
            for summary_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/summary-$summary_success-$summary_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeSummaryFailureAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7SummaryBeforeDb "$group_db" -e p7SummaryCold "$summary_cold" -e p7SummarySuccess "$summary_success" -e p7SummaryWorld "$new_world" -e p7SummaryConversation "$attach_conversation" -e p7SummarySource "$attach_message" -e p7SummaryTask "$summary_task" -e p7SummaryPrior "$summary_prior"
                summary_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySummaryPid=\([0-9]*\)$/\1/p' "$log")"
                summary_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySummaryDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySummaryTask=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_prior="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinarySummaryPrior=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                [[ "$summary_pid" =~ ^[1-9][0-9]*$ && "$summary_pid" != "$previous_pid" && "$summary_db" =~ ^[0-9a-f]{64}$ && "$obs_task" =~ ^p7-summary-task-[0-9a-f-]{36}$ && "$obs_prior" =~ ^p7-summary-prior-[0-9a-f-]{36}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinarySummaryCold=$summary_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinarySummarySuccess=$summary_success" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinarySummaryOriginalAndPrior=true' "$log"
                if [[ "$summary_cold" == true ]]; then [[ "$summary_db" == "$group_db" ]]; else [[ "$summary_db" != "$group_db" ]]; fi
                if [[ "$summary_task" != none ]]; then [[ "$summary_task" == "$obs_task" && "$summary_prior" == "$obs_prior" ]]; fi
                summary_task="$obs_task";summary_prior="$obs_prior";group_db="$summary_db";previous_pid="$summary_pid"
            done
            done
            autonomy_first=none;autonomy_watermark=none;autonomy_nonrule=none
            for autonomy_resume in false true; do
            for autonomy_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/autonomy-$autonomy_resume-$autonomy_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeAutonomyRuleWindowsAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7AutonomyBeforeDb "$group_db" -e p7AutonomyCold "$autonomy_cold" -e p7AutonomyResume "$autonomy_resume" -e p7AutonomyWorld "$new_world" -e p7AutonomyGroup "$group_conv" -e p7AutonomyFirstStart "$autonomy_first" -e p7AutonomyWatermark "$autonomy_watermark" -e p7AutonomyNonRule "$autonomy_nonrule"
                autonomy_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAutonomyPid=\([0-9]*\)$/\1/p' "$log")"
                autonomy_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAutonomyDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_first="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAutonomyFirstStart=\([0-9]*\)$/\1/p' "$log")"
                obs_watermark="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAutonomyWatermark=\([0-9]*\)$/\1/p' "$log")"
                obs_nonrule="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAutonomyNonRule=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$autonomy_pid" =~ ^[1-9][0-9]*$ && "$autonomy_pid" != "$previous_pid" && "$autonomy_db" =~ ^[0-9a-f]{64}$ && "$obs_first" =~ ^[0-9]+$ && "$obs_watermark" =~ ^[0-9]+$ && "$obs_nonrule" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAutonomyCold=$autonomy_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAutonomyResume=$autonomy_resume" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAutonomyNoAiNoDisabledReplay=true' "$log"
                if [[ "$autonomy_resume" == true ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAutonomyWindows=7' "$log"
                    if [[ "$autonomy_cold" == false ]]; then [[ "$obs_watermark" -eq $((autonomy_watermark+9*1800000)) ]]; fi
                else
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAutonomyWindows=6' "$log"
                    [[ "$obs_watermark" -eq $((obs_first+6*1800000)) ]]
                fi
                if [[ "$autonomy_first" != none ]]; then [[ "$obs_first" == "$autonomy_first" && "$obs_nonrule" == "$autonomy_nonrule" ]]; fi
                if [[ "$autonomy_cold" == true ]]; then [[ "$autonomy_db" == "$group_db" && "$obs_watermark" == "$autonomy_watermark" ]]; else [[ "$autonomy_db" != "$group_db" ]]; fi
                autonomy_first="$obs_first";autonomy_watermark="$obs_watermark";autonomy_nonrule="$obs_nonrule";group_db="$autonomy_db";previous_pid="$autonomy_pid"
            done
            done
            life_first=none;life_second=none;life_copy=none;life_grant=none;life_grant_rev=none;life_role_rev=none;life_unchanged=none;life_weight=none
            for life_revoke in false true; do
            for life_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/life-grant-$life_revoke-$life_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeLifeGrantAndBindingCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7LifeBeforeDb "$group_db" -e p7LifeCold "$life_cold" -e p7LifeRevoke "$life_revoke" -e p7LifeWorld "$new_world" -e p7LifeGroup "$group_conv" -e p7LifeOtherSource "$fresh_ui_id" -e p7LifeFirstMemory "$life_first" -e p7LifeSecondMemory "$life_second" -e p7LifeCopy "$life_copy" -e p7LifeGrantId "$life_grant" -e p7LifeGrantRevision "$life_grant_rev" -e p7LifeRoleRevision "$life_role_rev" -e p7LifeUnchanged "$life_unchanged" -e p7LifeWeightFingerprint "$life_weight"
                life_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifePid=\([0-9]*\)$/\1/p' "$log")"
                life_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_first="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeFirstMemory=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_second="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeSecondMemory=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_copy="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeCopy=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_grant="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeGrantId=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_grant_rev="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeGrantRevision=\([0-9]*\)$/\1/p' "$log")"
                obs_role_rev="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeRoleRevision=\([0-9]*\)$/\1/p' "$log")"
                obs_unchanged="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeUnchanged=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$life_pid" =~ ^[1-9][0-9]*$ && "$life_pid" != "$previous_pid" && "$life_db" =~ ^[0-9a-f]{64}$ && "$obs_first" =~ ^p7-life-first-[0-9a-f-]{36}$ && "$obs_second" =~ ^p7-life-second-[0-9a-f-]{36}$ && "$obs_grant" =~ ^life-grant-[0-9a-f-]{36}-[0-9]+$ && "$obs_grant_rev" =~ ^[1-9][0-9]*$ && "$obs_role_rev" =~ ^[1-9][0-9]*$ && "$obs_unchanged" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryLifeCold=$life_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryLifeRevoke=$life_revoke" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryLifeExactBindingsAndRevocation=true' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryLifeNativeInspection=true' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryLifeNativeUsageRead=true' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryLifeNativeInstallationRead=true' "$log"
                obs_weight="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryLifeNativeWeightFingerprint=\([a-z0-9]*\)$/\1/p' "$log")"
                if [[ "$life_revoke" == false ]]; then
                    [[ "$obs_weight" =~ ^[0-9a-f]{64}$ ]]
                    if [[ "$life_cold" == true ]]; then [[ "$obs_weight" == "$life_weight" ]]; fi
                    life_weight="$obs_weight"
                else [[ "$obs_weight" == none ]]; fi
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryLifeActualCombinedUi=$life_cold" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryLifeActualUsageUi=$life_cold" "$log"
                grep -Eq '^INSTRUMENTATION_STATUS: ordinaryLifeNativeUsageCount=[1-9][0-9]*$' "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryLifeActualUi=$life_cold" "$log"
                if [[ "$life_revoke" == true ]]; then
                    [[ "$obs_copy" =~ ^life-grant-[0-9a-f-]{36}-[0-9]+$ ]]
                    if [[ "$life_cold" == false ]]; then [[ "$obs_grant_rev" -eq $((life_grant_rev+2)) ]]; else [[ "$obs_copy" == "$life_copy" ]]; fi
                else [[ "$obs_copy" == none ]]; fi
                if [[ "$life_first" != none ]]; then [[ "$obs_first" == "$life_first" && "$obs_second" == "$life_second" && "$obs_grant" == "$life_grant" && "$obs_role_rev" == "$life_role_rev" && "$obs_unchanged" == "$life_unchanged" ]]; fi
                if [[ "$life_cold" == true ]]; then [[ "$life_db" == "$group_db" && "$obs_grant_rev" == "$life_grant_rev" ]]; else [[ "$life_db" != "$group_db" ]]; fi
                life_first="$obs_first";life_second="$obs_second";life_copy="$obs_copy";life_grant="$obs_grant";life_grant_rev="$obs_grant_rev";life_role_rev="$obs_role_rev";life_unchanged="$obs_unchanged";group_db="$life_db";previous_pid="$life_pid"
            done
            done
            reminder_attempt=none;reminder_turn=none;reminder_digest=none;reminder_count=none;weight_insight_digest=none
            for reminder_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/role-reminder-$reminder_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeRoleReminderAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7ReminderPriorDb "$group_db" -e p7ReminderCold "$reminder_cold" -e p7ReminderWorld "$new_world" -e p7ReminderAttempt "$reminder_attempt" -e p7ReminderTurn "$reminder_turn" -e p7ReminderDigest "$reminder_digest" -e p7WeightInsightDigest "$weight_insight_digest"
                reminder_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderPid=\([0-9]*\)$/\1/p' "$log")"
                reminder_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_attempt="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderAttempt=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_turn="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderTurn=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_count="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderUsageCount=\([0-9]*\)$/\1/p' "$log")"
                obs_weight_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryWeightInsightDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$obs_weight_digest" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWeightInsightCount=3' "$log"
                [[ "$reminder_pid" =~ ^[1-9][0-9]*$ && "$reminder_pid" != "$previous_pid" && "$reminder_db" =~ ^[0-9a-f]{64}$ && "$obs_attempt" =~ ^attempt-[0-9a-f-]{36}$ && "$obs_turn" =~ ^reminder-[0-9a-f-]{36}$ && "$obs_digest" =~ ^[0-9a-f]{64}$ && "$obs_count" =~ ^[1-9][0-9]*$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryReminderCold=$reminder_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryReminderExact=true' "$log"
                if [[ "$reminder_cold" == false ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryReminderStaleRefused=true' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWeightInsightStaleRefused=true' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWeightInsightDispatchRefused=true' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWeightInsightActualUi=true' "$log"
                else grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryReminderStaleRefused=false' "$log";
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWeightInsightStaleRefused=false' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWeightInsightDispatchRefused=false' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWeightInsightActualUi=false' "$log"; fi
                if [[ "$reminder_cold" == true ]]; then
                    [[ "$reminder_db" == "$group_db" && "$obs_attempt" == "$reminder_attempt" && "$obs_turn" == "$reminder_turn" && "$obs_digest" == "$reminder_digest" && "$obs_count" == "$reminder_count" && "$obs_weight_digest" == "$weight_insight_digest" ]]
                else [[ "$reminder_db" != "$group_db" ]]; fi
                reminder_attempt="$obs_attempt";reminder_turn="$obs_turn";reminder_digest="$obs_digest";reminder_count="$obs_count";weight_insight_digest="$obs_weight_digest";group_db="$reminder_db";previous_pid="$reminder_pid"
            done
            additional_usage=none;additional_protected=none
            for additional_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/additional-life-insight-$additional_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeAdditionalLifeInsightAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7AdditionalBeforeDb "$group_db" -e p7AdditionalCold "$additional_cold" -e p7LifeWorld "$new_world" -e p7LifeGroup "$group_conv" -e p7LifeOtherSource "$fresh_ui_id" -e p7LifeFirstMemory "$life_first" -e p7LifeSecondMemory "$life_second" -e p7LifeCopy "$life_copy" -e p7LifeRoleRevision "$life_role_rev" -e p7AdditionalUsageDigest "$additional_usage" -e p7AdditionalProtectedDigest "$additional_protected"
                additional_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAdditionalPid=\([0-9]*\)$/\1/p' "$log")"
                additional_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAdditionalDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_add_usage="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAdditionalUsageDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_add_protected="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAdditionalProtectedDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$additional_pid" =~ ^[1-9][0-9]*$ && "$additional_pid" != "$previous_pid" && "$additional_db" =~ ^[0-9a-f]{64}$ && "$obs_add_usage" =~ ^[0-9a-f]{64}$ && "$obs_add_protected" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAdditionalCold=$additional_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAdditionalCount=3' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAdditionalExact=true' "$log"
                if [[ "$additional_cold" == false ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAdditionalDispatchRefused=true' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAdditionalActualUi=true' "$log"
                    [[ "$additional_db" != "$group_db" ]]
                else
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAdditionalDispatchRefused=false' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAdditionalActualUi=false' "$log"
                    [[ "$additional_db" == "$group_db" && "$obs_add_usage" == "$additional_usage" && "$obs_add_protected" == "$additional_protected" ]]
                fi
                additional_usage="$obs_add_usage";additional_protected="$obs_add_protected";group_db="$additional_db";previous_pid="$additional_pid"
            done
            recurring_usage=none;recurring_protected=none;recurring_date=none
            for recurring_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/recurring-life-insight-$recurring_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeRecurringLifeInsightAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RecurringBeforeDb "$group_db" -e p7RecurringCold "$recurring_cold" -e p7LifeWorld "$new_world" -e p7LifeGroup "$group_conv" -e p7LifeOtherSource "$fresh_ui_id" -e p7LifeFirstMemory "$life_first" -e p7LifeSecondMemory "$life_second" -e p7LifeCopy "$life_copy" -e p7LifeRoleRevision "$life_role_rev" -e p7RecurringDate "$recurring_date" -e p7RecurringUsageDigest "$recurring_usage" -e p7RecurringProtectedDigest "$recurring_protected"
                recurring_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRecurringPid=\([0-9]*\)$/\1/p' "$log")"
                recurring_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRecurringDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_rec_usage="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRecurringUsageDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_rec_protected="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRecurringProtectedDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_rec_date="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRecurringDate=\([0-9-]*\)$/\1/p' "$log")"
                [[ "$recurring_pid" =~ ^[1-9][0-9]*$ && "$recurring_pid" != "$previous_pid" && "$recurring_db" =~ ^[0-9a-f]{64}$ && "$obs_rec_usage" =~ ^[0-9a-f]{64}$ && "$obs_rec_protected" =~ ^[0-9a-f]{64}$ && "$obs_rec_date" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRecurringCold=$recurring_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRecurringCount=3' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRecurringExact=true' "$log"
                if [[ "$recurring_cold" == false ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRecurringDispatchRefused=true' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRecurringActualUi=true' "$log"
                    [[ "$recurring_db" != "$group_db" ]]
                else
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRecurringDispatchRefused=false' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRecurringActualUi=false' "$log"
                    [[ "$recurring_db" == "$group_db" && "$obs_rec_usage" == "$recurring_usage" && "$obs_rec_protected" == "$recurring_protected" && "$obs_rec_date" == "$recurring_date" ]]
                fi
                recurring_usage="$obs_rec_usage";recurring_protected="$obs_rec_protected";recurring_date="$obs_rec_date";group_db="$recurring_db";previous_pid="$recurring_pid"
            done
            aggregate_usage=none;aggregate_protected=none;aggregate_date=none
            for aggregate_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/aggregate-life-insight-$aggregate_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeAggregateLifeInsightAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7AggregateBeforeDb "$group_db" -e p7AggregateCold "$aggregate_cold" -e p7LifeWorld "$new_world" -e p7LifeGroup "$group_conv" -e p7LifeOtherSource "$fresh_ui_id" -e p7LifeFirstMemory "$life_first" -e p7LifeSecondMemory "$life_second" -e p7LifeCopy "$life_copy" -e p7LifeRoleRevision "$life_role_rev" -e p7AggregateDate "$aggregate_date" -e p7AggregateUsageDigest "$aggregate_usage" -e p7AggregateProtectedDigest "$aggregate_protected"
                aggregate_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAggregatePid=\([0-9]*\)$/\1/p' "$log")"
                aggregate_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAggregateDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_agg_usage="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAggregateUsageDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_agg_protected="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAggregateProtectedDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_agg_date="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAggregateDate=\([0-9-]*\)$/\1/p' "$log")"
                [[ "$aggregate_pid" =~ ^[1-9][0-9]*$ && "$aggregate_pid" != "$previous_pid" && "$aggregate_db" =~ ^[0-9a-f]{64}$ && "$obs_agg_usage" =~ ^[0-9a-f]{64}$ && "$obs_agg_protected" =~ ^[0-9a-f]{64}$ && "$obs_agg_date" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAggregateCold=$aggregate_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAggregateCount=3' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAggregateExact=true' "$log"
                if [[ "$aggregate_cold" == false ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAggregateDispatchRefused=true' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAggregateActualUi=true' "$log"
                    [[ "$aggregate_db" != "$group_db" ]]
                else
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAggregateDispatchRefused=false' "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAggregateActualUi=false' "$log"
                    [[ "$aggregate_db" == "$group_db" && "$obs_agg_usage" == "$aggregate_usage" && "$obs_agg_protected" == "$aggregate_protected" && "$obs_agg_date" == "$aggregate_date" ]]
                fi
                aggregate_usage="$obs_agg_usage";aggregate_protected="$obs_agg_protected";aggregate_date="$obs_agg_date";group_db="$aggregate_db";previous_pid="$aggregate_pid"
            done
            role_control_digest=none;role_control_revision=none
            for role_control_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/role-controls-$role_control_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeRoleControlsUiAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7RoleControlsBeforeDb "$group_db" -e p7RoleControlsCold "$role_control_cold" -e p7LifeWorld "$new_world" -e p7LifeGroup "$group_conv" -e p7LifeOtherSource "$fresh_ui_id" -e p7LifeFirstMemory "$life_first" -e p7LifeSecondMemory "$life_second" -e p7LifeCopy "$life_copy" -e p7RoleControlsDigest "$role_control_digest" -e p7RoleControlsRevision "$role_control_revision"
                role_control_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRoleControlsPid=\([0-9]*\)$/\1/p' "$log")"
                role_control_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRoleControlsDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_ctl_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRoleControlsDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_ctl_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRoleControlsRevision=\([0-9]*\)$/\1/p' "$log")"
                [[ "$role_control_pid" =~ ^[1-9][0-9]*$ && "$role_control_pid" != "$previous_pid" && "$role_control_db" =~ ^[0-9a-f]{64}$ && "$obs_ctl_digest" =~ ^[0-9a-f]{64}$ && "$obs_ctl_revision" =~ ^[1-9][0-9]*$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRoleControlsCold=$role_control_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRoleControlsExact=true' "$log"
                if [[ "$role_control_cold" == false ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRoleControlsActualUi=true' "$log"
                    [[ "$role_control_db" != "$group_db" ]]
                else
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryRoleControlsActualUi=false' "$log"
                    [[ "$role_control_db" == "$group_db" && "$obs_ctl_digest" == "$role_control_digest" && "$obs_ctl_revision" == "$role_control_revision" ]]
                fi
                role_control_digest="$obs_ctl_digest";role_control_revision="$obs_ctl_revision";group_db="$role_control_db";previous_pid="$role_control_pid"
            done
            reminder_dispatch_attempt=none;reminder_dispatch_turn=none;reminder_dispatch_revision=0;reminder_dispatch_digest=none
            for reminder_dispatch_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/role-reminder-revocation-$reminder_dispatch_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeReminderDispatchRevocationAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7ReminderDispatchBeforeDb "$group_db" -e p7ReminderDispatchCold "$reminder_dispatch_cold" -e p7ReminderDispatchAttempt "$reminder_dispatch_attempt" -e p7ReminderDispatchTurn "$reminder_dispatch_turn" -e p7ReminderDispatchRevision "$reminder_dispatch_revision" -e p7ReminderDispatchDigest "$reminder_dispatch_digest"
                dispatch_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDispatchPid=\([0-9]*\)$/\1/p' "$log")"
                dispatch_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDispatchDb=\([0-9a-f]*\)$/\1/p' "$log")"
                dispatch_attempt="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDispatchAttempt=\(attempt-[0-9a-f-]*\)$/\1/p' "$log")"
                dispatch_turn="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDispatchTurn=\(reminder-[0-9a-f-]*\)$/\1/p' "$log")"
                dispatch_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDispatchRevision=\([0-9]*\)$/\1/p' "$log")"
                dispatch_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReminderDispatchDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$dispatch_pid" =~ ^[1-9][0-9]*$ && "$dispatch_pid" != "$previous_pid" && "$dispatch_db" =~ ^[0-9a-f]{64}$ && "$dispatch_attempt" =~ ^attempt-[0-9a-f-]{36}$ && "$dispatch_turn" =~ ^reminder-[0-9a-f-]{36}$ && "$dispatch_revision" =~ ^[1-9][0-9]*$ && "$dispatch_digest" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryReminderDispatchCold=$reminder_dispatch_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryReminderDispatchExact=true' "$log"
                if [[ "$reminder_dispatch_cold" == true ]]; then
                    [[ "$dispatch_db" == "$group_db" && "$dispatch_attempt" == "$reminder_dispatch_attempt" && "$dispatch_turn" == "$reminder_dispatch_turn" && "$dispatch_revision" == "$reminder_dispatch_revision" && "$dispatch_digest" == "$reminder_dispatch_digest" ]]
                else
                    [[ "$dispatch_db" != "$group_db" ]]
                fi
                previous_pid="$dispatch_pid";group_db="$dispatch_db";reminder_dispatch_attempt="$dispatch_attempt";reminder_dispatch_turn="$dispatch_turn";reminder_dispatch_revision="$dispatch_revision";reminder_dispatch_digest="$dispatch_digest"
            done
            reply_dispatch_refs=none;reply_dispatch_digest=none
            for reply_dispatch_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/reply-dispatch-revocation-$reply_dispatch_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryReplyDispatchTest run_case ordinaryNativeReplyDispatchRevocationAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7ReplyDispatchBeforeDb "$group_db" -e p7ReplyDispatchCold "$reply_dispatch_cold" -e p7ReplyDispatchRefs "$reply_dispatch_refs" -e p7ReplyDispatchDigest "$reply_dispatch_digest"
                reply_dispatch_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReplyDispatchPid=\([0-9]*\)$/\1/p' "$log")"
                reply_dispatch_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReplyDispatchDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_reply_dispatch_refs="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReplyDispatchRefs=\([a-z0-9,-]*\)$/\1/p' "$log")"
                obs_reply_dispatch_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryReplyDispatchDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$reply_dispatch_pid" =~ ^[1-9][0-9]*$ && "$reply_dispatch_pid" != "$previous_pid" && "$reply_dispatch_db" =~ ^[0-9a-f]{64}$ && "$obs_reply_dispatch_refs" =~ ^([0-9a-f-]{36},){5}attempt-[0-9a-f-]{36},attempt-[0-9a-f-]{36}$ && "$obs_reply_dispatch_digest" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryReplyDispatchCold=$reply_dispatch_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryReplyDispatchExact=true' "$log"
                if [[ "$reply_dispatch_cold" == false ]]; then
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryNativeProviderPlanChecked=true' "$log"
                fi
                if [[ "$reply_dispatch_cold" == true ]]; then
                    [[ "$reply_dispatch_db" == "$group_db" && "$obs_reply_dispatch_refs" == "$reply_dispatch_refs" && "$obs_reply_dispatch_digest" == "$reply_dispatch_digest" ]]
                else
                    [[ "$reply_dispatch_db" != "$group_db" ]]
                fi
                previous_pid="$reply_dispatch_pid";group_db="$reply_dispatch_db";reply_dispatch_refs="$obs_reply_dispatch_refs";reply_dispatch_digest="$obs_reply_dispatch_digest"
            done
            deferred_refs=none;deferred_digest=none
            for deferred_phase in seed claim read; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/deferred-foundation-$deferred_phase.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryDeferredReplyTest run_case ordinaryNativeDeferredReplyFoundation "$log" -e p7PriorFixturePid "$previous_pid" -e p7DeferredBeforeDb "$group_db" -e p7DeferredPhase "$deferred_phase" -e p7DeferredRefs "$deferred_refs" -e p7DeferredDigest "$deferred_digest"
                deferred_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredPid=\([0-9]*\)$/\1/p' "$log")"
                deferred_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_deferred_refs="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredRefs=\([a-z0-9,-]*\)$/\1/p' "$log")"
                obs_deferred_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$deferred_pid" =~ ^[1-9][0-9]*$ && "$deferred_pid" != "$previous_pid" && "$deferred_db" =~ ^[0-9a-f]{64}$ && "$obs_deferred_refs" =~ ^([0-9a-f-]{36},){3}deferred-[0-9a-f-]{36},([0-9a-f-]{36},){2}deferred-[0-9a-f-]{36},([0-9a-f-]{36},){3}deferred-[0-9a-f-]{36}$ && "$obs_deferred_digest" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryDeferredPhase=$deferred_phase" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryDeferredExact=true' "$log"
                if [[ "$deferred_phase" == read ]]; then
                    [[ "$deferred_db" == "$group_db" && "$obs_deferred_refs" == "$deferred_refs" && "$obs_deferred_digest" == "$deferred_digest" ]]
                else
                    [[ "$deferred_db" != "$group_db" ]]
                    if [[ "$deferred_phase" == claim ]]; then [[ "$obs_deferred_refs" == "$deferred_refs" ]]; fi
                fi
                previous_pid="$deferred_pid";group_db="$deferred_db";deferred_refs="$obs_deferred_refs";deferred_digest="$obs_deferred_digest"
            done
            IFS=, read -r deferred_ui_world deferred_ui_conversation _ <<< "$deferred_refs"
            deferred_ui_cancelled=none;deferred_ui_source=none;deferred_ui_reply=none;deferred_ui_digest=none;deferred_ui_immediate_source=none;deferred_ui_immediate_reply=none
            for deferred_ui_phase in seed resume read; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/deferred-ui-$deferred_ui_phase.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeDeferredUiAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7DeferredUiBeforeDb "$group_db" -e p7DeferredUiWorld "$deferred_ui_world" -e p7DeferredUiConversation "$deferred_ui_conversation" -e p7DeferredUiPhase "$deferred_ui_phase" -e p7DeferredUiCancelled "$deferred_ui_cancelled" -e p7DeferredUiSource "$deferred_ui_source" -e p7DeferredUiReply "$deferred_ui_reply" -e p7DeferredUiDigest "$deferred_ui_digest" -e p7DeferredUiImmediateSource "$deferred_ui_immediate_source" -e p7DeferredUiImmediateReply "$deferred_ui_immediate_reply"
                dui_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiPid=\([0-9]*\)$/\1/p' "$log")"
                dui_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiDb=\([0-9a-f]*\)$/\1/p' "$log")"
                dui_cancelled="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiCancelled=\([a-z0-9-]*\)$/\1/p' "$log")"
                dui_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiSource=\([a-z0-9-]*\)$/\1/p' "$log")"
                dui_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiReply=\([a-z0-9-]*\)$/\1/p' "$log")"
                dui_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                dui_immediate_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiImmediateSource=\([a-z0-9-]*\)$/\1/p' "$log")"
                dui_immediate_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredUiImmediateReply=\([a-z0-9-]*\)$/\1/p' "$log")"
                [[ "$dui_immediate_source" =~ ^[0-9a-f-]{36}$ && "$dui_immediate_reply" =~ ^message-batch-[0-9a-f-]{36}-0$ && "$dui_immediate_source" != "$dui_cancelled" && "$dui_immediate_source" != "$dui_source" && "$dui_immediate_reply" != "$dui_reply" ]]
                if [[ "$deferred_ui_phase" != seed ]]; then [[ "$dui_immediate_source" == "$deferred_ui_immediate_source" && "$dui_immediate_reply" == "$deferred_ui_immediate_reply" ]]; fi
                [[ "$dui_pid" =~ ^[1-9][0-9]*$ && "$dui_pid" != "$previous_pid" && "$dui_db" =~ ^[0-9a-f]{64}$ && "$dui_cancelled" =~ ^[0-9a-f-]{36}$ && "$dui_source" =~ ^[0-9a-f-]{36}$ && "$dui_source" != "$dui_cancelled" && "$dui_digest" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryDeferredUiPhase=$deferred_ui_phase" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryDeferredUiExact=true' "$log"
                if [[ "$deferred_ui_phase" == seed ]]; then
                    [[ "$dui_reply" == none && "$dui_db" != "$group_db" ]]
                elif [[ "$deferred_ui_phase" == resume ]]; then
                    [[ "$dui_reply" =~ ^message-batch-[0-9a-f-]{36}-0$ && "$dui_db" != "$group_db" && "$dui_source" == "$deferred_ui_source" && "$dui_cancelled" == "$deferred_ui_cancelled" ]]
                else
                    [[ "$dui_db" == "$group_db" && "$dui_source" == "$deferred_ui_source" && "$dui_cancelled" == "$deferred_ui_cancelled" && "$dui_reply" == "$deferred_ui_reply" && "$dui_digest" == "$deferred_ui_digest" ]]
                fi
                previous_pid="$dui_pid";group_db="$dui_db";deferred_ui_cancelled="$dui_cancelled";deferred_ui_source="$dui_source";deferred_ui_reply="$dui_reply";deferred_ui_digest="$dui_digest";deferred_ui_immediate_source="$dui_immediate_source";deferred_ui_immediate_reply="$dui_immediate_reply"
            done
            group_deferred_refs=none;group_deferred_digest=none
            for group_deferred_phase in seed resume read; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/group-deferred-$group_deferred_phase.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeGroupDeferredUiAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7GroupDeferredBeforeDb "$group_db" -e p7GroupDeferredPhase "$group_deferred_phase" -e p7GroupDeferredRefs "$group_deferred_refs" -e p7GroupDeferredDigest "$group_deferred_digest"
                gd_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupDeferredPid=\([0-9]*\)$/\1/p' "$log")"
                gd_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupDeferredDb=\([0-9a-f]*\)$/\1/p' "$log")"
                gd_refs="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupDeferredRefs=\([a-z0-9,-]*\)$/\1/p' "$log")"
                gd_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryGroupDeferredDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$gd_pid" =~ ^[1-9][0-9]*$ && "$gd_pid" != "$previous_pid" && "$gd_db" =~ ^[0-9a-f]{64}$ && "$gd_digest" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryGroupDeferredPhase=$group_deferred_phase" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryGroupDeferredExact=true' "$log"
                if [[ "$group_deferred_phase" == seed ]]; then
                    [[ "$gd_db" != "$group_db" && "$gd_refs" =~ ^([0-9a-f-]{36},){3}none,none,none,none,none$ ]]
                elif [[ "$group_deferred_phase" == resume ]]; then
                    [[ "$gd_db" != "$group_db" && "$gd_refs" =~ ^([0-9a-f-]{36},){3}(message-batch-[0-9a-f-]{36}-0,){2}[0-9a-f-]{36},message-batch-[0-9a-f-]{36}-0,message-batch-[0-9a-f-]{36}-0$ ]]
                    [[ "${gd_refs%%,message-batch-*}" == "${group_deferred_refs%%,none*}" ]]
                else
                    [[ "$gd_db" == "$group_db" && "$gd_refs" == "$group_deferred_refs" && "$gd_digest" == "$group_deferred_digest" ]]
                fi
                previous_pid="$gd_pid";group_db="$gd_db";group_deferred_refs="$gd_refs";group_deferred_digest="$gd_digest"
            done
            activity_usage=none;activity_preserved=none
            for activity_channel in private group; do
            activity_public=none;activity_member=none;activity_hidden=none;activity_scene=none;activity_message=none;activity_conversation=none;activity_unchanged=none
            for activity_stage in seed read delete deleted-read; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/activity-projection-$activity_channel-$activity_stage.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeActivityProjectionAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7ActivityBeforeDb "$group_db" -e p7ActivityChannel "$activity_channel" -e p7ActivityStage "$activity_stage" -e p7ActivityWorld "$new_world" -e p7ActivityGroup "$group_conv" -e p7ActivityOtherSource "$fresh_ui_id" -e p7ActivityPublic "$activity_public" -e p7ActivityMember "$activity_member" -e p7ActivityHidden "$activity_hidden" -e p7ActivityScene "$activity_scene" -e p7ActivityMessage "$activity_message" -e p7ActivityConversation "$activity_conversation" -e p7ActivityUnchanged "$activity_unchanged"
                activity_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityPid=\([0-9]*\)$/\1/p' "$log")"
                activity_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_pub="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityPublic=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_member="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityMember=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_hidden="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityHidden=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_scene="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityScene=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityMessage=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                obs_conv="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityConversation=\([A-Za-z0-9._:-]*\)$/\1/p' "$log")"
                obs_unchanged="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityUnchanged=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$activity_pid" =~ ^[1-9][0-9]*$ && "$activity_pid" != "$previous_pid" && "$activity_db" =~ ^[0-9a-f]{64}$ && "$obs_unchanged" =~ ^[0-9a-f]{64}$ && "$obs_conv" =~ ^[A-Za-z0-9][A-Za-z0-9._:-]{0,119}$ ]]
                for proof_id in "$obs_pub" "$obs_member" "$obs_hidden" "$obs_scene" "$obs_message"; do [[ "$proof_id" =~ ^activity-[0-9a-f-]{36}-[0-9]+$ ]]; done
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActivityStage=$activity_stage" "$log"
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActivityChannel=$activity_channel" "$log"
                if [[ "$activity_channel" == group ]]; then [[ "$obs_conv" == "$group_conv" ]]; else [[ "$obs_conv" != "$group_conv" ]]; fi
                if [[ "$activity_preserved" != none ]]; then [[ "$obs_unchanged" == "$activity_preserved" ]]; fi
                activity_preserved="$obs_unchanged"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryActivityProjectionAndDeletion=true' "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryWorldActivityNativeQueryVerified=true' "$log"
                obs_usage="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryActivityUsageCount=\([0-9]*\)$/\1/p' "$log")"
                [[ "$obs_usage" =~ ^[1-9][0-9]*$ ]]
                if [[ "$activity_usage" != none ]]; then [[ "$obs_usage" == "$activity_usage" ]]; fi
                activity_usage="$obs_usage"
                if [[ "$activity_stage" != seed ]]; then
                    [[ "$obs_pub" == "$activity_public" && "$obs_member" == "$activity_member" && "$obs_hidden" == "$activity_hidden" && "$obs_scene" == "$activity_scene" && "$obs_message" == "$activity_message" && "$obs_conv" == "$activity_conversation" && "$obs_unchanged" == "$activity_unchanged" ]]
                fi
                if [[ "$activity_stage" == read || "$activity_stage" == deleted-read ]]; then [[ "$activity_db" == "$group_db" ]]; else [[ "$activity_db" != "$group_db" ]]; fi
                activity_public="$obs_pub";activity_member="$obs_member";activity_hidden="$obs_hidden";activity_scene="$obs_scene";activity_message="$obs_message";activity_conversation="$obs_conv";activity_unchanged="$obs_unchanged";group_db="$activity_db";previous_pid="$activity_pid"
            done
            done
            timing_refs=none;timing_digest=none
            for timing_cold in false true; do
                adb shell am force-stop "$app.test"
                adb shell am force-stop "$app"
                log="$results/reply-timing-$timing_cold.txt"
                klass=com.yubin.formyself.KanataP7OrdinaryReplyTimingTest run_case ordinaryNativeReplyTimingAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7TimingBeforeDb "$group_db" -e p7TimingCold "$timing_cold" -e p7TimingWorld "$new_world" -e p7TimingGroup "$group_conv" -e p7TimingRefs "$timing_refs" -e p7TimingDigest "$timing_digest"
                timing_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryTimingPid=\([0-9]*\)$/\1/p' "$log")"
                timing_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryTimingDb=\([0-9a-f]*\)$/\1/p' "$log")"
                obs_timing_refs="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryTimingRefs=\([a-z0-9,-]*\)$/\1/p' "$log")"
                obs_timing_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryTimingDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                [[ "$timing_pid" =~ ^[1-9][0-9]*$ && "$timing_pid" != "$previous_pid" && "$timing_db" =~ ^[0-9a-f]{64}$ && "$obs_timing_refs" =~ ^([0-9a-f-]{36},){2}deferred-[0-9a-f-]{36},[0-9a-f-]{36},deferred-[0-9a-f-]{36},([0-9a-f-]{36},){2}[0-9a-f-]{36},[0-9a-f-]{36},deferred-[0-9a-f-]{36}$ && "$obs_timing_digest" =~ ^[0-9a-f]{64}$ ]]
                grep -Fxq "INSTRUMENTATION_STATUS: ordinaryTimingCold=$timing_cold" "$log"
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryTimingExact=true' "$log"
                if [[ "$timing_cold" == true ]]; then [[ "$timing_db" == "$group_db" && "$obs_timing_refs" == "$timing_refs" && "$obs_timing_digest" == "$timing_digest" ]]; else [[ "$timing_db" != "$group_db" ]]; fi
                timing_refs="$obs_timing_refs";timing_digest="$obs_timing_digest";group_db="$timing_db";previous_pid="$timing_pid"
            done
            # Native proactive messages and real OS notifications are distinct
            # durable phases. Run after the other directory proofs because
            # this signed synthetic fixture advances the selected world's time.
            for contact_case in off denied sent ambiguous; do
                contact_notifications=true;contact_permission=false
                contact_task=none;contact_message=none;contact_id=none;contact_at=0;contact_digest=none;contact_platform=none;contact_state=none
                case "$contact_case" in
                    off) contact_notifications=false;contact_phases=(generate read);;
                    denied) contact_phases=(generate claim deliver settle read);;
                    sent) contact_permission=true;contact_phases=(generate claim deliver settle read);;
                    ambiguous) contact_phases=(generate claim read);;
                esac
                for contact_phase in "${contact_phases[@]}"; do
                    adb shell am force-stop "$app.test"
                    adb shell am force-stop "$app"
                    case "$contact_phase" in
                        generate) contact_state=none;;
                        claim) contact_state=dispatching;;
                        deliver)
                            [[ "$contact_state" == dispatching ]]
                            if [[ "$contact_permission" == true ]]; then
                                adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
                                adb shell appops set "$app" SCHEDULE_EXACT_ALARM allow
                            else
                                adb shell pm revoke "$app" android.permission.POST_NOTIFICATIONS
                            fi;;
                        settle) [[ "$contact_platform" == "$contact_case" ]];contact_state="$contact_platform";;
                    esac
                    log="$results/contact-$contact_case-$contact_phase.txt"
                    klass=com.yubin.formyself.KanataP7OrdinaryContactLifecycleTest run_case ordinaryContactLifecycle "$log" -e p7PriorFixturePid "$previous_pid" -e p7ContactBeforeDb "$group_db" -e p7ContactPhase "$contact_phase" -e p7ContactWorld "$new_world" -e p7ContactConversation "$attach_conversation" -e p7ContactNotifications "$contact_notifications" -e p7ContactPermission "$contact_permission" -e p7ContactOutcome "$contact_state" -e p7ContactTask "$contact_task" -e p7ContactMessage "$contact_message" -e p7ContactNotificationId "$contact_id" -e p7ContactAt "$contact_at" -e p7ContactOtherDigest "$contact_digest"
                    contact_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactPid=\([0-9]*\)$/\1/p' "$log")"
                    contact_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactDb=\([0-9a-f]*\)$/\1/p' "$log")"
                    obs_task="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactTask=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                    obs_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactMessage=\([A-Za-z0-9-]*\)$/\1/p' "$log")"
                    obs_id="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactNotificationId=\([0-9]*\)$/\1/p' "$log")"
                    obs_at="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactAt=\([0-9]*\)$/\1/p' "$log")"
                    obs_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactOtherDigest=\([0-9a-f]*\)$/\1/p' "$log")"
                    obs_platform="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryContactPlatformOutcome=\([a-z]*\)$/\1/p' "$log")"
                    [[ "$contact_pid" =~ ^[1-9][0-9]*$ && "$contact_pid" != "$previous_pid" && "$contact_db" =~ ^[0-9a-f]{64}$ && "$obs_task" =~ ^contact-[0-9a-f-]{36}-[1-9][0-9]*$ && "$obs_message" =~ ^contact-[0-9a-f-]{36}-[1-9][0-9]*$ && "$obs_id" =~ ^910[0-9]{6}$ && "$obs_at" =~ ^[1-9][0-9]*$ && "$obs_digest" =~ ^[0-9a-f]{64}$ ]]
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryContactPhase=$contact_phase" "$log"
                    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryContactOutcome=$contact_state" "$log"
                    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryContactExact=true' "$log"
                    if [[ "$contact_phase" != generate ]]; then
                        [[ "$obs_task" == "$contact_task" && "$obs_message" == "$contact_message" && "$obs_id" == "$contact_id" && "$obs_at" == "$contact_at" && "$obs_digest" == "$contact_digest" ]]
                    fi
                    if [[ "$contact_phase" == read || "$contact_phase" == deliver ]]; then [[ "$contact_db" == "$group_db" ]]; else [[ "$contact_db" != "$group_db" ]]; fi
                    if [[ "$contact_phase" == deliver ]]; then
                        [[ "$obs_platform" == "$contact_case" ]]
                        contact_platform="$obs_platform"
                        adb shell am force-stop "$app.test"
                        adb shell am force-stop "$app"
                        adb shell pm revoke "$app" android.permission.POST_NOTIFICATIONS
                        adb shell appops set "$app" SCHEDULE_EXACT_ALARM default
                    else [[ "$obs_platform" == none ]]; fi
                    contact_task="$obs_task";contact_message="$obs_message";contact_id="$obs_id";contact_at="$obs_at";contact_digest="$obs_digest";group_db="$contact_db";previous_pid="$contact_pid"
                done
            done
            echo "P7 fresh native directory creation and independent cold reopen verified"
            exit 0
        fi
        fresh_reply_id="none"
        for fresh_reply_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-reply-$fresh_reply_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryFreshReplySessionTest run_case freshPrivateReplyColdReadback "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshReplyCold "$fresh_reply_cold" -e p7FreshReplySource "$fresh_ui_id" -e p7FreshReplyId "$fresh_reply_id"
            fresh_reply_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshReplyPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_reply_id="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshReplyId=\([0-9a-f-]*\)$/\1/p' "$log")"
            [[ "$fresh_reply_pid" =~ ^[1-9][0-9]*$ && "$fresh_reply_pid" != "$previous_pid" && "$observed_reply_id" =~ ^[0-9a-f-]{36}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshReplyCold=$fresh_reply_cold" "$log"
            if [[ "$fresh_reply_cold" == true ]]; then [[ "$fresh_reply_id" == "$observed_reply_id" ]]; else fresh_reply_id="$observed_reply_id"; fi
            previous_pid="$fresh_reply_pid"
        done
        fresh_synthetic_source="none"
        fresh_synthetic_reply="none"
        for fresh_synthetic_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-synthetic-ui-$fresh_synthetic_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshSyntheticReplyUiRoundTrip "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshSyntheticUiCold "$fresh_synthetic_cold" -e p7FreshPriorReplyId "$fresh_reply_id" -e p7FreshSyntheticUiSourceId "$fresh_synthetic_source" -e p7FreshSyntheticUiReplyId "$fresh_synthetic_reply"
            fresh_synthetic_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshSyntheticUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshSyntheticUiSourceId=\([0-9a-f-]*\)$/\1/p' "$log")"
            observed_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshSyntheticUiReplyId=\([0-9a-f-]*\)$/\1/p' "$log")"
            [[ "$fresh_synthetic_pid" =~ ^[1-9][0-9]*$ && "$fresh_synthetic_pid" != "$previous_pid" && "$observed_source" =~ ^[0-9a-f-]{36}$ && "$observed_reply" =~ ^[0-9a-f-]{36}$ && "$observed_reply" != "$fresh_reply_id" ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshSyntheticUiCold=$fresh_synthetic_cold" "$log"
            if [[ "$fresh_synthetic_cold" == true ]]; then
                [[ "$fresh_synthetic_source" == "$observed_source" && "$fresh_synthetic_reply" == "$observed_reply" ]]
            else
                fresh_synthetic_source="$observed_source"
                fresh_synthetic_reply="$observed_reply"
            fi
            previous_pid="$fresh_synthetic_pid"
        done
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        # Seed disjoint ordinary conversations with pending and interrupted
        # running task receipts, not the conversation used by the provider tests.
        log="$results/publish-$scenario-fresh-deferred-backup-fixture.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryDeferredBackupTest run_case createIndependentDeferredBackupFixture "$log" -e p7PriorFixturePid "$previous_pid"
        deferred_backup_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredBackupFixturePid=\([0-9][0-9]*\)$/\1/p' "$log")"
        deferred_backup_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryDeferredBackupFixtureDigest=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$deferred_backup_pid" =~ ^[1-9][0-9]*$ && "$deferred_backup_pid" != "$previous_pid" && "$deferred_backup_digest" =~ ^[0-9a-f]{64}$ ]]
        previous_pid="$deferred_backup_pid"
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-backup-ui.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case exportsFirstGenerationFromActualSettingsUi "$log" -e p7PriorFixturePid "$previous_pid"
        fresh_backup_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshBackupPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        filename="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshExportFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
        refused_filename="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRefusedFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
        [[ "$fresh_backup_pid" =~ ^[1-9][0-9]*$ && "$fresh_backup_pid" != "$previous_pid" && "$filename" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$refused_filename" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$filename" != "$refused_filename" ]]
        [[ "$(adb shell stat -c %s "/sdcard/Download/$refused_filename" | tr -d '\r')" == 0 ]]
        exported="$(mktemp)"
        trap 'rm -f "$exported"' EXIT
        adb pull "/sdcard/Download/$filename" "$exported"
        [[ -s "$exported" ]]
        export_hash="$(sha256sum "$exported" | cut -d' ' -f1)"
        [[ "$export_hash" =~ ^[0-9a-f]{64}$ ]]
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        adb shell -T "run-as $app sh -c 'umask 077; mkdir -p cache; cat > cache/p7-fresh-export.kpb1'" < "$exported"
        rm -f "$exported"
        trap - EXIT
        log="$results/publish-$scenario-fresh-backup-cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case firstGenerationSettingsExportColdSemanticReadback "$log" -e p7PriorFixturePid "$fresh_backup_pid" -e p7ExportedSha "$export_hash" -e p7FreshSyntheticUiSourceId "$fresh_synthetic_source" -e p7FreshSyntheticUiReplyId "$fresh_synthetic_reply" -e p7DeferredBackupDigest "$deferred_backup_digest"
        cold_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshBackupColdPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        [[ "$cold_pid" =~ ^[1-9][0-9]*$ && "$cold_pid" != "$fresh_backup_pid" ]]
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshBackupSemanticVerified=true' "$log"
        previous_pid="$cold_pid"
        fresh_full_source="none"
        fresh_full_reply="none"
        for fresh_full_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-full-ui-$fresh_full_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshFullProviderUiRoundTrip "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshFullProviderUiCold "$fresh_full_cold" -e p7FreshFullSourceId "$fresh_full_source" -e p7FreshFullReplyId "$fresh_full_reply"
            full_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshFullUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshFullUiSourceId=\([0-9a-f-]*\)$/\1/p' "$log")"
            observed_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshFullUiReplyId=\(message-batch-[0-9a-f-]*-0\)$/\1/p' "$log")"
            [[ "$full_pid" =~ ^[1-9][0-9]*$ && "$full_pid" != "$previous_pid" && "$observed_source" =~ ^[0-9a-f-]{36}$ && "$observed_reply" =~ ^message-batch-[0-9a-f-]{36}-0$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshFullUiCold=$fresh_full_cold" "$log"
            if [[ "$fresh_full_cold" == true ]]; then
                [[ "$fresh_full_source" == "$observed_source" && "$fresh_full_reply" == "$observed_reply" ]]
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshFullUsageColdVerified=true' "$log"
            else
                fresh_full_source="$observed_source"
                fresh_full_reply="$observed_reply"
            fi
            previous_pid="$full_pid"
        done
        # Independent native vault source revision, encrypted separately from
        # the chat image and immutable Auth frame. Both passwords are synthetic.
        native_vault_digest=none
        for vault_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-native-vault-$vault_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshNativeVaultSeedAndColdVerification "$log" -e p7PriorFixturePid "$previous_pid" -e p7NativeVaultCold "$vault_cold" -e p7NativeVaultDigest "$native_vault_digest"
            vault_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshNativeVaultPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_vault="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshNativeVaultDigest=\([0-9a-f]*\)$/\1/p' "$log")"
            [[ "$vault_pid" =~ ^[1-9][0-9]*$ && "$vault_pid" != "$previous_pid" && "$observed_vault" =~ ^[0-9a-f]{64}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshNativeVaultCold=$vault_cold" "$log"
            if [[ "$vault_cold" == true ]]; then [[ "$native_vault_digest" == "$observed_vault" ]]; fi
            native_vault_digest="$observed_vault"
            previous_pid="$vault_pid"
        done
        # Durable append intent, frame, HEAD, retire intent, independent cold.
        # Every phase is a distinct instrumentation/app process, and pending
        # ciphertext is never exposed through ordinary vault reads.
        vault_append_intent=none
        vault_append_target=none
        for append_phase in intent frame head complete cold; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-vault-append-$append_phase.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshNativeVaultAppendInterruptedCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7NativeVaultAppendPhase "$append_phase" -e p7NativeVaultPriorRevision "$native_vault_digest" -e p7NativeVaultAppendIntent "$vault_append_intent" -e p7NativeVaultAppendTarget "$vault_append_target"
            append_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshVaultAppendPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_intent="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshVaultAppendIntent=\([0-9a-f]*\)$/\1/p' "$log")"
            observed_target="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshVaultAppendTarget=\([0-9a-f]*\)$/\1/p' "$log")"
            [[ "$append_pid" =~ ^[1-9][0-9]*$ && "$append_pid" != "$previous_pid" && "$observed_intent" =~ ^[0-9a-f]{64}$ && "$observed_target" =~ ^[0-9a-f]{64}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshVaultAppendPhase=$append_phase" "$log"
            if [[ "$append_phase" != intent ]]; then
                [[ "$vault_append_intent" == "$observed_intent" && "$vault_append_target" == "$observed_target" ]]
            fi
            vault_append_intent="$observed_intent"
            vault_append_target="$observed_target"
            previous_pid="$append_pid"
        done
        native_vault_digest="$vault_append_target"
        # Actual native secure form, master-password refusal and saved record.
        # Independent cold process then independently reads the same revision.
        vault_ui_digest=none
        for vault_ui_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-vault-ui-$vault_ui_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshVaultUiAddAndCold "$log" -e p7PriorFixturePid "$previous_pid" -e p7VaultUiCold "$vault_ui_cold" -e p7NativeVaultDigest "$native_vault_digest" -e p7VaultUiDigest "$vault_ui_digest"
            ui_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshVaultUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_ui="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshVaultUiDigest=\([0-9a-f]*\)$/\1/p' "$log")"
            [[ "$ui_pid" =~ ^[1-9][0-9]*$ && "$ui_pid" != "$previous_pid" && "$observed_ui" =~ ^[0-9a-f]{64}$ && "$native_vault_digest" != "$observed_ui" ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshVaultUiCold=$vault_ui_cold" "$log"
            grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshVaultUiRotated=false' "$log"
            if [[ "$vault_ui_cold" == true ]]; then [[ "$vault_ui_digest" == "$observed_ui" ]]; fi
            vault_ui_digest="$observed_ui"
            previous_pid="$ui_pid"
        done
        native_vault_digest="$vault_ui_digest"
        if [[ "$suite" == fresh-initial || "$suite" == fresh-initial-rollback ]]; then
            # This lane must not create a restore artifact. The actual initial
            # native source already contains the verified offline provider turn.
            run_fresh_rotation true "$fresh_full_source" "$fresh_full_reply"
            run_fresh_rotated_ui_and_backup true "$fresh_full_source" "$fresh_full_reply"
            echo "P7_CI_INITIAL_ROTATION_COMPLETE suite=$suite direction=$rotation_direction"
            continue
        fi
        fresh_stage_digest="none"
        fresh_stage_head="none"
        if [[ "$scenario" == pre-head-rollback ]]; then
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-restore-actual-settings.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case freshGenerationRestoreActualSettingsPrepare "$log" -e p7PriorFixturePid "$previous_pid" -e p7ExportedFilename "$filename"
            stage_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStagePid=\([0-9][0-9]*\)$/\1/p' "$log")"
            fresh_stage_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageDigest=\([0-9a-f]*\)$/\1/p' "$log")"
            fresh_stage_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageHead=\([0-9a-f]*\)$/\1/p' "$log")"
            fresh_original="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageOriginalGen=\(gen-[0-9a-f-]*\)$/\1/p' "$log")"
            fresh_original_hash="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageOriginalHash=\([0-9a-f]*\)$/\1/p' "$log")"
            [[ "$stage_pid" =~ ^[1-9][0-9]*$ && "$stage_pid" != "$previous_pid" && "$fresh_stage_digest" =~ ^[0-9a-f]{64}$ && "$fresh_stage_head" =~ ^[0-9a-f]{64}$ && "$fresh_original" =~ ^gen-[0-9a-f-]{36}$ && "$fresh_original_hash" =~ ^[0-9a-f]{64}$ ]]
            grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRestoreActualSettingsPrepared=true' "$log"
            previous_pid="$stage_pid"
        else
        for fresh_stage_cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-restore-stage-$fresh_stage_cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshRestoreStageAndColdVerification "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRestoreStageCold "$fresh_stage_cold" -e p7FreshRestoreStageDigest "$fresh_stage_digest" -e p7ExportedSha "$export_hash" -e p7FreshFullSourceId "$fresh_full_source" -e p7FreshFullReplyId "$fresh_full_reply" -e p7FreshSyntheticUiSourceId "$fresh_synthetic_source" -e p7FreshSyntheticUiReplyId "$fresh_synthetic_reply" -e p7DeferredBackupDigest "$deferred_backup_digest"
            stage_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStagePid=\([0-9][0-9]*\)$/\1/p' "$log")"
            observed_stage="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageDigest=\([0-9a-f]*\)$/\1/p' "$log")"
            observed_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageHead=\([0-9a-f]*\)$/\1/p' "$log")"
            [[ "$stage_pid" =~ ^[1-9][0-9]*$ && "$stage_pid" != "$previous_pid" && "$observed_stage" =~ ^[0-9a-f]{64}$ && "$observed_head" =~ ^[0-9a-f]{64}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageCold=$fresh_stage_cold" "$log"
            if [[ "$fresh_stage_cold" == true ]]; then
                [[ "$fresh_stage_digest" == "$observed_stage" && "$fresh_stage_head" == "$observed_head" ]]
            else
                fresh_stage_digest="$observed_stage"
                fresh_stage_head="$observed_head"
            fi
            observed_original="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageOriginalGen=\(gen-[0-9a-f-]*\)$/\1/p' "$log")"
            observed_hash="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreStageOriginalHash=\([0-9a-f]*\)$/\1/p' "$log")"
            [[ "$observed_original" =~ ^gen-[0-9a-f-]{36}$ && "$observed_hash" =~ ^[0-9a-f]{64}$ ]]
            if [[ "$fresh_stage_cold" == true ]]; then
                [[ "$fresh_original" == "$observed_original" && "$fresh_original_hash" == "$observed_hash" ]]
            else
                fresh_original="$observed_original"
                fresh_original_hash="$observed_hash"
            fi
            previous_pid="$stage_pid"
        done
        fi
        fresh_decision_head="$fresh_stage_head"
        fresh_selected=""
        fresh_direction=target
        fresh_decision_phase=DECIDE_TARGET
        if [[ "$scenario" == pre-head-rollback ]]; then
            fresh_direction=previous
            fresh_decision_phase=DECIDE_PREVIOUS
        fi
        fresh_phases=(PREPARE "$fresh_decision_phase" VERIFY FINALIZE READ_FINALIZED)
        fresh_actual_recovery=false
        if [[ "$scenario" == pre-head-rollback ]]; then
            fresh_phases=("$fresh_decision_phase" VERIFY FINALIZE READ_FINALIZED)
            fresh_actual_recovery=true
        fi
        for fresh_phase in "${fresh_phases[@]}"; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-restore-$fresh_phase.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshRestoreDecisionAndColdReadback "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRestorePhase "$fresh_phase" -e p7FreshRestoreActualRecoveryUi "$fresh_actual_recovery" -e p7FreshRestoreDirection "$fresh_direction" -e p7FreshRestoreExpectedHead "$fresh_decision_head" -e p7FreshRestoreStageDigest "$fresh_stage_digest" -e p7FreshRestoreOriginalGen "$fresh_original" -e p7FreshRestoreOriginalHash "$fresh_original_hash" -e p7FreshFullSourceId "$fresh_full_source" -e p7FreshFullReplyId "$fresh_full_reply" -e p7FreshSyntheticUiSourceId "$fresh_synthetic_source" -e p7FreshSyntheticUiReplyId "$fresh_synthetic_reply" -e p7DeferredBackupDigest "$deferred_backup_digest"
            decision_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreDecisionPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            decision_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreDecisionHead=\([0-9a-f]*\)$/\1/p' "$log")"
            selected="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreDecisionActive=\(gen-[0-9a-f-]*\)$/\1/p' "$log")"
            [[ "$decision_pid" =~ ^[1-9][0-9]*$ && "$decision_pid" != "$previous_pid" && "$decision_head" =~ ^[0-9a-f]{64}$ && "$selected" =~ ^gen-[0-9a-f-]{36}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRestoreDecisionPhase=$fresh_phase" "$log"
            if [[ "$fresh_actual_recovery" == true && ( "$fresh_phase" == "$fresh_decision_phase" || "$fresh_phase" == FINALIZE ) ]]; then
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRestoreActualUiRecovery=true' "$log"
            fi
            if [[ "$fresh_phase" == PREPARE ]]; then
                [[ "$selected" == "$fresh_original" && "$decision_head" != "$fresh_decision_head" ]]
            elif [[ "$fresh_phase" == "$fresh_decision_phase" ]]; then
                [[ "$selected" != "$fresh_original" && "$decision_head" != "$fresh_decision_head" ]]
                fresh_selected="$selected"
            else
                [[ "$selected" == "$fresh_selected" ]]
                if [[ "$fresh_phase" == FINALIZE ]]; then [[ "$decision_head" != "$fresh_decision_head" ]]; else [[ "$decision_head" == "$fresh_decision_head" ]]; fi
            fi
            fresh_decision_head="$decision_head"
            previous_pid="$decision_pid"
        done
        fresh_resumed_message=""
        for cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-restore-resume-$cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryFreshRestoreStageTest run_case freshRestoreWriteAndIndependentReadback "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRestoreCold "$cold" -e p7FreshRestoreDirection "$fresh_direction" -e p7FreshRestoreExpectedHead "$fresh_decision_head" -e p7FreshRestoreStageDigest "$fresh_stage_digest" -e p7FreshRestoreSelected "$fresh_selected" -e p7FreshRestoreOriginalGen "$fresh_original" -e p7FreshRestoreOriginalHash "$fresh_original_hash" -e p7FreshFullSourceId "$fresh_full_source" -e p7FreshFullReplyId "$fresh_full_reply" -e p7FreshSyntheticUiSourceId "$fresh_synthetic_source" -e p7FreshSyntheticUiReplyId "$fresh_synthetic_reply" -e p7FreshRestoreMessageId "${fresh_resumed_message:-none}" -e p7DeferredBackupDigest "$deferred_backup_digest"
            resume_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreResumePid=\([0-9][0-9]*\)$/\1/p' "$log")"
            resume_msg="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoreResumeMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
            [[ "$resume_pid" =~ ^[1-9][0-9]*$ && "$resume_pid" != "$previous_pid" && "$resume_msg" =~ ^[0-9a-f-]{36}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRestoreResumeCold=$cold" "$log"
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRestoreResumeDirection=$fresh_direction" "$log"
            if [[ "$cold" == true ]]; then [[ "$resume_msg" == "$fresh_resumed_message" ]]; else fresh_resumed_message="$resume_msg"; fi
            previous_pid="$resume_pid"
        done
        restored_ui_message="none"
        for cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-restored-ui-$cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshRestoredUiColdRoundTrip "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRestoredUiCold "$cold" -e p7FreshRestoredUiMessageId "$restored_ui_message" -e p7FreshRestoreMessageId "$fresh_resumed_message" -e p7FreshRestoreDirection "$fresh_direction" -e p7FreshRestoreExpectedHead "$fresh_decision_head" -e p7FreshRestoreSelected "$fresh_selected" -e p7FreshRestoreOriginalGen "$fresh_original" -e p7FreshRestoreOriginalHash "$fresh_original_hash" -e p7FreshFullSourceId "$fresh_full_source"
            ui_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoredUiPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            ui_msg="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoredUiMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
            [[ "$ui_pid" =~ ^[1-9][0-9]*$ && "$ui_pid" != "$previous_pid" && "$ui_msg" =~ ^[0-9a-f-]{36}$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRestoredUiCold=$cold" "$log"
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRestoredUiDirection=$fresh_direction" "$log"
            if [[ "$cold" == true ]]; then [[ "$ui_msg" == "$restored_ui_message" ]]; else restored_ui_message="$ui_msg"; fi
            previous_pid="$ui_pid"
        done
        restored_synthetic="none"
        restored_full_source="none"
        restored_full_reply="none"
        for cold in false true; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/publish-$scenario-fresh-restored-reply-$cold.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryFreshRestoredReplyUiRoundTrip "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRestoredReplyCold "$cold" -e p7FreshRestoredUiMessageId "$restored_ui_message" -e p7FreshRestoredSyntheticId "$restored_synthetic" -e p7FreshRestoredFullSource "$restored_full_source" -e p7FreshRestoredFullReply "$restored_full_reply" -e p7FreshRestoreExpectedHead "$fresh_decision_head" -e p7FreshRestoreOriginalGen "$fresh_original" -e p7FreshRestoreOriginalHash "$fresh_original_hash"
            reply_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoredReplyPid=\([0-9][0-9]*\)$/\1/p' "$log")"
            a="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoredSyntheticId=\([0-9a-f-]*\)$/\1/p' "$log")"
            b="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoredFullSource=\([0-9a-f-]*\)$/\1/p' "$log")"
            c="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRestoredFullReply=\(message-batch-[0-9a-f-]*-0\)$/\1/p' "$log")"
            [[ "$reply_pid" =~ ^[1-9][0-9]*$ && "$reply_pid" != "$previous_pid" && "$a" =~ ^[0-9a-f-]{36}$ && "$b" =~ ^[0-9a-f-]{36}$ && "$c" =~ ^message-batch-[0-9a-f-]{36}-0$ ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryFreshRestoredReplyCold=$cold" "$log"
            if [[ "$cold" == true ]]; then
                [[ "$a" == "$restored_synthetic" && "$b" == "$restored_full_source" && "$c" == "$restored_full_reply" ]]
            else
                restored_synthetic="$a"; restored_full_source="$b"; restored_full_reply="$c"
            fi
            previous_pid="$reply_pid"
        done
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/publish-$scenario-fresh-restored-backup-ui.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case exportsFirstGenerationFromActualSettingsUi "$log" -e p7PriorFixturePid "$previous_pid" -e p7FreshRestoredBackup true
        export_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshBackupPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        restored_filename="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshExportFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
        restored_refused="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshRefusedFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
        [[ "$export_pid" =~ ^[1-9][0-9]*$ && "$export_pid" != "$previous_pid" && "$restored_filename" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$restored_refused" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ && "$restored_filename" != "$restored_refused" && "$restored_filename" != "$filename" ]]
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRestoredBackupUi=true' "$log"
        [[ "$(adb shell stat -c %s "/sdcard/Download/$restored_refused" | tr -d '\r')" == 0 ]]
        exported="$(mktemp)"
        trap 'rm -f "$exported"' EXIT
        adb pull "/sdcard/Download/$restored_filename" "$exported"
        [[ -s "$exported" ]]
        restored_export_hash="$(sha256sum "$exported" | cut -d' ' -f1)"
        [[ "$restored_export_hash" =~ ^[0-9a-f]{64}$ ]]
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        adb shell -T "run-as $app sh -c 'umask 077; mkdir -p cache; cat > cache/p7-fresh-restored-export.kpb1'" < "$exported"
        rm -f "$exported"
        trap - EXIT
        log="$results/publish-$scenario-fresh-restored-backup-cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case firstGenerationSettingsExportColdSemanticReadback "$log" -e p7PriorFixturePid "$export_pid" -e p7FreshRestoredBackup true -e p7ExportedSha "$restored_export_hash" -e p7FreshSyntheticUiSourceId "$fresh_synthetic_source" -e p7FreshSyntheticUiReplyId "$fresh_synthetic_reply" -e p7FreshRestoredFullSource "$restored_full_source" -e p7FreshRestoredFullReply "$restored_full_reply"
        restored_backup_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryFreshBackupColdPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        [[ "$restored_backup_pid" =~ ^[1-9][0-9]*$ && "$restored_backup_pid" != "$export_pid" ]]
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryFreshRestoredBackupColdVerified=true' "$log"
        previous_pid="$restored_backup_pid"
        run_fresh_rotation false "$restored_full_source" "$restored_full_reply"
        run_fresh_rotated_ui_and_backup false "$restored_full_source" "$restored_full_reply"
    fi
done

fi
if [[ "$suite" == fresh || "$suite" == fresh-rollback || "$suite" == fresh-initial || "$suite" == fresh-initial-rollback ]]; then
    echo "P7_CI_FRESH_SUITE_COMPLETE suite=$suite"
    exit 0
fi

run_legacy_group_provider() {
    local prior="$1" route="$2" rollback="$3" label="$4" repeat_head=none directory_db=none
    local restored_group_world=none restored_group_conv=none restored_group_source=none restored_group_r1=none restored_group_r2=none
    local restored_life_actor=none restored_life_binding_rev=none restored_life_grant_rev=none restored_life_attempt=none restored_life_turn=none restored_life_digest=none restored_revision_message=none restored_revision_digest=none restored_policy_source=none restored_policy_reply=none restored_policy_revision=0 restored_policy_digest=none
    local obs_life_actor obs_life_binding_rev obs_life_grant_rev obs_life_attempt obs_life_turn obs_life_digest obs_revision_message obs_revision_digest obs_policy_source obs_policy_reply obs_policy_revision obs_policy_digest
    local restored_group_cold log obs_pid obs_world obs_conv obs_source obs_r1 obs_r2 obs_db obs_head
    for restored_group_cold in false true; do
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/legacy-group-$label-$route-$restored_group_cold.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryRepeatGroupProviderAndCold "$log" -e p7PriorFixturePid "$prior" -e p7RepeatRestoreHead "$repeat_head" -e p7LegacyGroupRoute "$route" -e p7MigratedRotationRollback "$rollback" -e p7DirectoryPriorDb "$directory_db" -e p7RestoredGroupCold "$restored_group_cold" -e p7RestoredGroupWorld "$restored_group_world" -e p7RestoredGroupConversation "$restored_group_conv" -e p7RestoredGroupSource "$restored_group_source" -e p7RestoredGroupReply1 "$restored_group_r1" -e p7RestoredGroupReply2 "$restored_group_r2" -e p7RestoredLifeActor "$restored_life_actor" -e p7RestoredLifeBindingRevision "$restored_life_binding_rev" -e p7RestoredLifeGrantRevision "$restored_life_grant_rev" -e p7RestoredLifeAttempt "$restored_life_attempt" -e p7RestoredLifeTurn "$restored_life_turn" -e p7RestoredLifeDigest "$restored_life_digest" -e p7RestoredRevisionMessage "$restored_revision_message" -e p7RestoredRevisionDigest "$restored_revision_digest" -e p7RestoredPolicySource "$restored_policy_source" -e p7RestoredPolicyReply "$restored_policy_reply" -e p7RestoredPolicyRevision "$restored_policy_revision" -e p7RestoredPolicyDigest "$restored_policy_digest"
        obs_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupPid=\([0-9]*\)$/\1/p' "$log")"
        obs_world="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupWorld=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_conv="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupConversation=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupSource=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_r1="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupReply1=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
        obs_r2="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupReply2=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
        obs_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupHead=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$obs_head" =~ ^[0-9a-f]{64}$ ]]
        obs_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredGroupDb=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$obs_pid" =~ ^[1-9][0-9]*$ && "$obs_pid" != "$prior" && "$obs_world" =~ ^[0-9a-f-]{36}$ && "$obs_conv" =~ ^[0-9a-f-]{36}$ && "$obs_source" =~ ^[0-9a-f-]{36}$ && "$obs_r1" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_r2" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_r1" != "$obs_r2" && "$obs_db" =~ ^[0-9a-f]{64}$ ]]
        obs_life_actor="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeActor=\(.*\)$/\1/p' "$log")"
        obs_life_binding_rev="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeBindingRevision=\(.*\)$/\1/p' "$log")"
        obs_life_grant_rev="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeGrantRevision=\(.*\)$/\1/p' "$log")"
        obs_life_attempt="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeAttempt=\(.*\)$/\1/p' "$log")"
        obs_life_turn="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeTurn=\(.*\)$/\1/p' "$log")"
        obs_life_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredLifeDigest=\(.*\)$/\1/p' "$log")"
        [[ "$obs_life_actor" =~ ^[0-9a-f-]{36}$ && "$obs_life_binding_rev" =~ ^[1-9][0-9]*$ && "$obs_life_grant_rev" =~ ^1$ && "$obs_life_attempt" =~ ^attempt-[0-9a-f-]{36}$ && "$obs_life_turn" =~ ^reminder-[0-9a-f-]{36}$ && "$obs_life_digest" =~ ^[0-9a-f]{64}$ ]]
        obs_revision_message="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredRevisionMessage=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_revision_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredRevisionDigest=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$obs_revision_message" =~ ^[0-9a-f-]{36}$ && "$obs_revision_digest" =~ ^[0-9a-f]{64}$ ]]
        obs_policy_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicySource=\([0-9a-f-]*\)$/\1/p' "$log")"
        obs_policy_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicyReply=\(message-batch-[0-9a-f-]*\)$/\1/p' "$log")"
        obs_policy_revision="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicyRevision=\([0-9]*\)$/\1/p' "$log")"
        obs_policy_digest="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryRestoredPolicyDigest=\([0-9a-f]*\)$/\1/p' "$log")"
        [[ "$obs_policy_source" =~ ^[0-9a-f-]{36}$ && "$obs_policy_reply" =~ ^message-batch-[0-9a-f-]+-0$ && "$obs_policy_revision" =~ ^[1-9][0-9]*$ && "$obs_policy_digest" =~ ^[0-9a-f]{64}$ && "$obs_policy_reply" != "$obs_r1" && "$obs_policy_reply" != "$obs_r2" ]]
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRestoredLifeExact=true" "$log"
        grep -Fxq "INSTRUMENTATION_STATUS: ordinaryRestoredLifeCold=$restored_group_cold" "$log"
        if [[ "$restored_group_cold" == true ]]; then [[ "$repeat_head" == "$obs_head" && "$restored_group_world" == "$obs_world" && "$restored_group_conv" == "$obs_conv" && "$restored_group_source" == "$obs_source" && "$restored_group_r1" == "$obs_r1" && "$restored_group_r2" == "$obs_r2" && "$directory_db" == "$obs_db" && "$restored_life_actor" == "$obs_life_actor" && "$restored_life_binding_rev" == "$obs_life_binding_rev" && "$restored_life_grant_rev" == "$obs_life_grant_rev" && "$restored_life_attempt" == "$obs_life_attempt" && "$restored_life_turn" == "$obs_life_turn" && "$restored_life_digest" == "$obs_life_digest" && "$restored_revision_message" == "$obs_revision_message" && "$restored_revision_digest" == "$obs_revision_digest" && "$restored_policy_source" == "$obs_policy_source" && "$restored_policy_reply" == "$obs_policy_reply" && "$restored_policy_revision" == "$obs_policy_revision" && "$restored_policy_digest" == "$obs_policy_digest" ]]; fi
        restored_life_actor="$obs_life_actor"; restored_life_binding_rev="$obs_life_binding_rev"; restored_life_grant_rev="$obs_life_grant_rev"; restored_life_attempt="$obs_life_attempt"; restored_life_turn="$obs_life_turn"; restored_life_digest="$obs_life_digest"; restored_revision_message="$obs_revision_message"; restored_revision_digest="$obs_revision_digest"; restored_policy_source="$obs_policy_source"; restored_policy_reply="$obs_policy_reply"; restored_policy_revision="$obs_policy_revision"; restored_policy_digest="$obs_policy_digest"
        prior="$obs_pid"; repeat_head="$obs_head"; restored_group_world="$obs_world"; restored_group_conv="$obs_conv"; restored_group_source="$obs_source"; restored_group_r1="$obs_r1"; restored_group_r2="$obs_r2"; directory_db="$obs_db"
    done
    run_lifecycle_saf_card "$prior" "$directory_db" "$route" "$rollback" none "$label"
    legacy_group_final_pid="$lifecycle_card_final_pid"
}

# Independent legacy-source fixture; do not reuse enrollment or active-store state.
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
run_case legacyNativeSourceReadsPinnedEncryptedPrimaryAndArchive "$results/legacy-native-source.txt"
grep -Eq '^INSTRUMENTATION_STATUS: ordinaryNativeLegacySourceReadPid=[1-9][0-9]*$' "$results/legacy-native-source.txt"

# Independent complete legacy dataset, not the small ciphertext compatibility sample.
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
run_case legacyNativeSnapshotVerifiesFullDatasetAndEveryArchive "$results/legacy-native-snapshot.txt"
grep -Eq '^INSTRUMENTATION_STATUS: ordinaryNativeLegacySnapshotReadPid=[1-9][0-9]*$' "$results/legacy-native-snapshot.txt"

for scenario in normal pre-head-interrupt before-rotation-reply before-rotation-rollback before-rotation-interrupted; do
    interrupt=false
    [[ "$scenario" != pre-head-interrupt ]] || interrupt=true
# Dynamic source -> M5 importer -> unpublished encrypted SQLite; test normal publication and an independent interrupted publication.
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
run_case legacyNativeSnapshotMigratesDynamicallyIntoUnpublishedSqlCipher "$results/legacy-native-migration-$scenario.txt"
grep -Eq '^INSTRUMENTATION_STATUS: ordinaryNativeLegacySqlCipherMigrationPid=[1-9][0-9]*$' "$results/legacy-native-migration-$scenario.txt"

# Keep the sealed native candidate and old store, discard only the prior processes.
migration_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeLegacySqlCipherMigrationPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-native-migration-$scenario.txt")"
[[ "$migration_pid" =~ ^[1-9][0-9]*$ ]]
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
run_case legacySealedCandidateReopensAfterProcessDeath "$results/legacy-native-migration-cold-$scenario.txt" -e p7PriorFixturePid "$migration_pid" -e p7LegacyInterrupt "$interrupt"
candidate_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeLegacyCandidateColdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-native-migration-cold-$scenario.txt")"
[[ "$candidate_pid" =~ ^[1-9][0-9]*$ && "$candidate_pid" != "$migration_pid" ]]

if [[ "$interrupt" == true ]]; then
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNativeLegacyPreHeadInterruptedPid=$candidate_pid" "$results/legacy-native-migration-cold-$scenario.txt"
else
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNativeLegacyPublicationPid=$candidate_pid" "$results/legacy-native-migration-cold-$scenario.txt"
fi
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
run_case legacyPublishedMigrationColdReadback "$results/legacy-native-publication-cold-$scenario.txt" -e p7PriorFixturePid "$candidate_pid" -e p7LegacyResume "$interrupt"
published_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeLegacyPublishedColdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-native-publication-cold-$scenario.txt")"
[[ "$published_pid" =~ ^[1-9][0-9]*$ && "$published_pid" != "$candidate_pid" && "$published_pid" != "$migration_pid" ]]

if [[ "$interrupt" == true ]]; then
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryNativeLegacyAuthenticatedResumePid=$published_pid" "$results/legacy-native-publication-cold-$scenario.txt"
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case legacyPublishedMigrationColdReadback "$results/legacy-native-publication-resumed.txt" -e p7PriorFixturePid "$published_pid"
    third_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeLegacyPublishedColdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-native-publication-resumed.txt")"
    [[ "$third_pid" =~ ^[1-9][0-9]*$ && "$third_pid" != "$published_pid" && "$third_pid" != "$candidate_pid" && "$third_pid" != "$migration_pid" ]]
else
    third_pid="$published_pid"
fi
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case legacyMigratedBusinessConversation "$results/legacy-migrated-business-write-$scenario.txt" -e p7PriorFixturePid "$third_pid" -e p7MigratedWrite true
    business_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMigratedNativeTurnWrittenPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-migrated-business-write-$scenario.txt")"
    [[ "$business_pid" =~ ^[1-9][0-9]*$ && "$business_pid" != "$third_pid" ]]
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case legacyMigratedBusinessConversation "$results/legacy-migrated-business-cold-$scenario.txt" -e p7PriorFixturePid "$business_pid"
    business_cold_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMigratedNativeTurnColdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-migrated-business-cold-$scenario.txt")"
    [[ "$business_cold_pid" =~ ^[1-9][0-9]*$ && "$business_cold_pid" != "$business_pid" && "$business_cold_pid" != "$third_pid" ]]
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case legacyMigratedForegroundSession "$results/legacy-migrated-session-write-$scenario.txt" -e p7PriorFixturePid "$business_cold_pid" -e p7MigratedSessionWrite true
    session_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMigratedForegroundSessionWrittenPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-migrated-session-write-$scenario.txt")"
    [[ "$session_pid" =~ ^[1-9][0-9]*$ && "$session_pid" != "$business_cold_pid" ]]
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case legacyMigratedForegroundSession "$results/legacy-migrated-session-cold-$scenario.txt" -e p7PriorFixturePid "$session_pid"
    session_cold_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMigratedForegroundSessionColdPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-migrated-session-cold-$scenario.txt")"
    [[ "$session_cold_pid" =~ ^[1-9][0-9]*$ && "$session_cold_pid" != "$session_pid" && "$session_cold_pid" != "$business_cold_pid" ]]
    if [[ "$scenario" == before-rotation-* ]]; then
        # Independently seeded migration: do not change the other 100 cases or
        # require a password rotation/restore to use the native reply flow.
        prior_pid="$session_cold_pid"
        full_ui_reply=""
        for cold_full_ui in false true; do
            marker=ordinaryNativeFullProviderUiCommitPid
            if [[ "$cold_full_ui" == true ]]; then marker=ordinaryNativeFullProviderUiColdPid; fi
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/legacy-$scenario-provider-ui-$cold_full_ui.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeFullProviderUiRoundTrip "$log" -e p7PriorFixturePid "$prior_pid" -e p7BeforeRotation true -e p7FullProviderUiCold "$cold_full_ui"
            ui_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\([0-9][0-9]*\)$/\1/p" "$log")"
            current_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeFullProviderUiReplyId=\(message-batch-[0-9a-f-]*-0\)$/\1/p' "$log")"
            [[ "$ui_pid" =~ ^[1-9][0-9]*$ && "$ui_pid" != "$prior_pid" && "$current_reply" =~ ^message-batch-[0-9a-f-]{36}-0$ ]]
            if [[ "$cold_full_ui" == true ]]; then
                [[ "$current_reply" == "$full_ui_reply" ]]
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryNativeFullProviderUsageColdVerified=true' "$log"
            else full_ui_reply="$current_reply"; fi
            prior_pid="$ui_pid"
        done
        if [[ "$scenario" == before-rotation-reply ]]; then
            run_legacy_group_provider "$prior_pid" migrated false "$scenario"
            prior_pid="$legacy_group_final_pid"
        fi
        # Actual Settings export must work without first rotating or restoring.
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/legacy-$scenario-settings-export.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case exportsCurrentRestoredDatabaseFromActualSettingsUi "$log" -e p7PriorFixturePid "$prior_pid" -e p7BeforeRotation true
        backup_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeSettingsBackupPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        filename="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBeforeRotationExportFilename=\(p7-ordinary-backup-[0-9a-f-]*\.kpb1\)$/\1/p' "$log")"
        [[ "$backup_pid" =~ ^[1-9][0-9]*$ && "$backup_pid" != "$prior_pid" && "$filename" =~ ^p7-ordinary-backup-[0-9a-f-]{36}\.kpb1$ ]]
        # Dedicated emulator only: pull the exact freshly created document,
        # not any other Downloads content, into a temporary local file.
        exported="$(mktemp)"
        trap 'rm -f "$exported"' EXIT
        adb pull "/sdcard/Download/$filename" "$exported"
        [[ -s "$exported" ]]
        export_hash="$(sha256sum "$exported" | cut -d' ' -f1)"
        [[ "$export_hash" =~ ^[0-9a-f]{64}$ ]]
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        adb shell -T "run-as $app sh -c 'umask 077; mkdir -p cache; cat > cache/p7-before-rotation-export.kpb1'" < "$exported"
        rm -f "$exported"
        trap - EXIT
        log="$results/legacy-$scenario-settings-cold-decode.txt"
        klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case beforeRotationSettingsExportColdSemanticReadback "$log" -e p7PriorFixturePid "$backup_pid" -e p7ExportedSha "$export_hash"
        cold_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBeforeRotationSettingsBackupColdPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        [[ "$cold_pid" =~ ^[1-9][0-9]*$ && "$cold_pid" != "$backup_pid" ]]
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryBeforeRotationSettingsBackupSemanticVerified=true' "$log"
        # Fresh OPEN through real Settings, then distinct processes decide,
        # verify and finalize. PREVIOUS retains a post-export message; TARGET
        # restores the actual exported snapshot without it.
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        log="$results/legacy-$scenario-restore-prepare.txt"
        restore_pre_head=false
        [[ "$scenario" != before-rotation-interrupted ]] || restore_pre_head=true
        klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case beforeRotationRestoreActualSettingsPrepare "$log" -e p7PriorFixturePid "$cold_pid" -e p7ExportedFilename "$filename" -e p7RestorePreHead "$restore_pre_head" -e p7ExportedSha "$export_hash"
        prior_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBeforeRotationRestorePreparedPid=\([0-9][0-9]*\)$/\1/p' "$log")"
        [[ "$prior_pid" =~ ^[1-9][0-9]*$ && "$prior_pid" != "$cold_pid" ]]
        if [[ "$restore_pre_head" == true ]]; then
            grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryBeforeRotationRestorePreHeadUnchanged=true' "$log"
        fi
        previous=false
        [[ "$scenario" != before-rotation-rollback && "$restore_pre_head" != true ]] || previous=true
        for phase in decide verify finalize write cold; do
            adb shell am force-stop "$app.test"
            adb shell am force-stop "$app"
            log="$results/legacy-$scenario-restore-$phase.txt"
            klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case beforeRotationRestoreDecisionAndColdReadback "$log" -e p7PriorFixturePid "$prior_pid" -e p7RestorePrevious "$previous" -e p7RestoreOriginalPhase "$phase"
            restore_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryBeforeRotationRestorePhasePid=\([0-9][0-9]*\)$/\1/p' "$log")"
            [[ "$restore_pid" =~ ^[1-9][0-9]*$ && "$restore_pid" != "$prior_pid" ]]
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryBeforeRotationRestorePhase=$phase" "$log"
            if [[ "$restore_pre_head" == true && "$phase" == decide ]]; then
                grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryBeforeRotationRestoreColdPrepared=true' "$log"
            fi
            prior_pid="$restore_pid"
        done
        continue
    fi
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case legacyMigratedRotationPreparation "$results/legacy-migrated-rotation-prepared-$scenario.txt" -e p7PriorFixturePid "$session_cold_pid" -e p7MigratedRotationPrepare true
    rotation_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMigratedRotationPreparedPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-migrated-rotation-prepared-$scenario.txt")"
    [[ "$rotation_pid" =~ ^[1-9][0-9]*$ && "$rotation_pid" != "$session_cold_pid" ]]
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    run_case legacyMigratedRotationPreparation "$results/legacy-migrated-rotation-prepared-cold-$scenario.txt" -e p7PriorFixturePid "$rotation_pid"
    rotation_cold_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryMigratedRotationPreparedColdPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-migrated-rotation-prepared-cold-$scenario.txt")"
    [[ "$rotation_cold_pid" =~ ^[1-9][0-9]*$ && "$rotation_cold_pid" != "$rotation_pid" && "$rotation_cold_pid" != "$session_cold_pid" ]]
    rollback=false
    [[ "$scenario" != normal ]] || rollback=true
    prior_pid="$rotation_cold_pid"
    for phase in decide replay finalize cold; do
        case "$phase" in
            decide) marker=ordinaryMigratedRotationDurableDecisionPid ;;
            replay) marker=ordinaryMigratedRotationReplayedPid ;;
            finalize) marker=ordinaryMigratedRotationFinalizedPid ;;
            cold) marker=ordinaryMigratedRotationFinalizedColdPid ;;
        esac
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case legacyMigratedRotationDecisionRecovery "$results/legacy-migrated-rotation-$scenario-$phase.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationPhase "$phase" -e p7MigratedRotationRollback "$rollback"
        next_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-migrated-rotation-$scenario-$phase.txt")"
        [[ "$next_pid" =~ ^[1-9][0-9]*$ && "$next_pid" != "$prior_pid" ]]
        prior_pid="$next_pid"
    done
    for resume in write cold; do
        flag=false
        marker=ordinaryRotatedSessionColdPid
        if [[ "$resume" == write ]]; then flag=true; marker=ordinaryRotatedSessionWrittenPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case legacyMigratedRotationResumedSession "$results/legacy-rotated-session-$scenario-$resume.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7RotatedSessionWrite "$flag"
        resumed_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-rotated-session-$scenario-$resume.txt")"
        [[ "$resumed_pid" =~ ^[1-9][0-9]*$ && "$resumed_pid" != "$prior_pid" ]]
        prior_pid="$resumed_pid"
    done
    if [[ "$scenario" == normal ]]; then
        run_legacy_group_provider "$prior_pid" rotated "$rollback" "$scenario"
        prior_pid="$legacy_group_final_pid"
    fi
    for backup_phase in export import cold; do
        case "$backup_phase" in
            export) marker=ordinaryActiveBackupExportPid ;;
            import) marker=ordinaryActiveBackupImportPid ;;
            cold) marker=ordinaryActiveBackupColdPid ;;
        esac
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        klass=com.yubin.formyself.KanataP7OrdinaryActiveBackupTest run_case ordinaryActiveBackupRoundTrip "$results/legacy-rotated-backup-$scenario-$backup_phase.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7ActiveBackupPhase "$backup_phase"
        backup_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-rotated-backup-$scenario-$backup_phase.txt")"
        [[ "$backup_pid" =~ ^[1-9][0-9]*$ && "$backup_pid" != "$prior_pid" ]]
        if [[ "$rollback" == false && "$backup_phase" == export ]]; then
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActiveBackupSafVerifiedPid=$backup_pid" "$results/legacy-rotated-backup-$scenario-$backup_phase.txt"
        fi
        prior_pid="$backup_pid"
    done
    for stage_phase in stage stageCold; do
        marker=ordinaryActiveRestoreStagePid
        if [[ "$stage_phase" == stageCold ]]; then marker=ordinaryActiveRestoreStageColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        klass=com.yubin.formyself.KanataP7OrdinaryActiveBackupTest run_case ordinaryActiveBackupNativeStage "$results/legacy-rotated-restore-$scenario-$stage_phase.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7ActiveBackupPhase "$stage_phase"
        restore_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-rotated-restore-$scenario-$stage_phase.txt")"
        [[ "$restore_pid" =~ ^[1-9][0-9]*$ && "$restore_pid" != "$prior_pid" ]]
        if [[ "$rollback" == false && "$stage_phase" == stage ]]; then
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActiveRestoreSafStagePid=$restore_pid" "$results/legacy-rotated-restore-$scenario-$stage_phase.txt"
        fi
        prior_pid="$restore_pid"
    done
    for restore_phase in decide verify finalize readback; do
        case "$restore_phase" in
            decide) marker=ordinaryActiveRestoreDecidePid ;;
            verify) marker=ordinaryActiveRestoreVerifyPid ;;
            finalize) marker=ordinaryActiveRestoreFinalizePid ;;
            readback) marker=ordinaryActiveRestoreReadbackPid ;;
        esac
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        klass=com.yubin.formyself.KanataP7OrdinaryActiveBackupTest run_case ordinaryActiveRestoreDecisionRecovery "$results/legacy-rotated-restore-$scenario-$restore_phase.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7ActiveBackupPhase "$restore_phase"
        decision_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-rotated-restore-$scenario-$restore_phase.txt")"
        [[ "$decision_pid" =~ ^[1-9][0-9]*$ && "$decision_pid" != "$prior_pid" ]]
        if [[ "$rollback" == false && "$restore_phase" == decide ]]; then
            grep -Fxq "INSTRUMENTATION_STATUS: ordinaryActiveRestoreNativeDecisionUiPid=$decision_pid" "$results/legacy-rotated-restore-$scenario-$restore_phase.txt"
        fi
        prior_pid="$decision_pid"
    done
    for writing in true false; do
        marker=ordinaryRestoredSessionWrittenPid
        if [[ "$writing" == false ]]; then marker=ordinaryRestoredSessionColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case legacyMigratedRestoreResumedSession "$results/legacy-restored-session-$scenario-$writing.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7RestoredSessionWrite "$writing"
        session_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-session-$scenario-$writing.txt")"
        [[ "$session_pid" =~ ^[1-9][0-9]*$ && "$session_pid" != "$prior_pid" ]]
        prior_pid="$session_pid"
    done
    for writing in true false; do
        marker=ordinaryRendererCommandWritePid
        if [[ "$writing" == false ]]; then marker=ordinaryRendererCommandColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case ordinaryRestoredRendererCommandSession "$results/legacy-restored-command-$scenario-$writing.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7CommandSessionWrite "$writing"
        command_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-command-$scenario-$writing.txt")"
        [[ "$command_pid" =~ ^[1-9][0-9]*$ && "$command_pid" != "$prior_pid" ]]
        prior_pid="$command_pid"
    done
    for writing in true false; do
        marker=ordinaryCapacitorChatWritePid
        if [[ "$writing" == false ]]; then marker=ordinaryCapacitorChatColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryCapacitorChatRoundTrip "$results/legacy-restored-capacitor-$scenario-$writing.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7CapacitorChatWrite "$writing"
        bridge_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-capacitor-$scenario-$writing.txt")"
        [[ "$bridge_pid" =~ ^[1-9][0-9]*$ && "$bridge_pid" != "$prior_pid" ]]
        prior_pid="$bridge_pid"
    done
    for writing in true false; do
        marker=ordinaryNativeChatUiWritePid
        if [[ "$writing" == false ]]; then marker=ordinaryNativeChatUiColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeChatUiRoundTrip "$results/legacy-restored-ui-$scenario-$writing.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7NativeChatUiWrite "$writing"
        ui_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-ui-$scenario-$writing.txt")"
        [[ "$ui_pid" =~ ^[1-9][0-9]*$ && "$ui_pid" != "$prior_pid" ]]
        prior_pid="$ui_pid"
    done
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    klass=com.yubin.formyself.KanataP7OrdinaryPortableSettingsUiTest run_case exportsCurrentRestoredDatabaseFromActualSettingsUi "$results/legacy-restored-settings-backup-$scenario.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback"
settings_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: ordinaryNativeSettingsBackupPid=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-settings-backup-$scenario.txt")"
    [[ "$settings_pid" =~ ^[1-9][0-9]*$ && "$settings_pid" != "$prior_pid" ]]
    prior_pid="$settings_pid"
    for cold_reply in false true; do
        reply_marker=ordinaryNativePrivateReplyCommitPid
        if [[ "$cold_reply" == true ]]; then reply_marker=ordinaryNativePrivateReplyColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case restoredNativePrivateReplyRehearsal "$results/legacy-restored-private-reply-$scenario-$cold_reply.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7PrivateReplyCold "$cold_reply"
        reply_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $reply_marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-private-reply-$scenario-$cold_reply.txt")"
        [[ "$reply_pid" =~ ^[1-9][0-9]*$ && "$reply_pid" != "$prior_pid" ]]
        prior_pid="$reply_pid"
    done
    for cold_ui_reply in false true; do
        reply_ui_marker=ordinaryNativeSyntheticReplyUiCommitPid
        if [[ "$cold_ui_reply" == true ]]; then reply_ui_marker=ordinaryNativeSyntheticReplyUiColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeSyntheticReplyUiRoundTrip "$results/legacy-restored-synthetic-reply-ui-$scenario-$cold_ui_reply.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7SyntheticReplyUiCold "$cold_ui_reply"
        reply_ui_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $reply_ui_marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-synthetic-reply-ui-$scenario-$cold_ui_reply.txt")"
        [[ "$reply_ui_pid" =~ ^[1-9][0-9]*$ && "$reply_ui_pid" != "$prior_pid" ]]
        prior_pid="$reply_ui_pid"
    done
    context_hash=""
    for cold_context in false true; do
        context_marker=ordinaryNativeFullReplyContextPid
        if [[ "$cold_context" == true ]]; then context_marker=ordinaryNativeFullReplyContextColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case restoredNativeFullReplyContextRehearsal "$results/legacy-restored-full-context-$scenario-$cold_context.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7NativeFullContextCold "$cold_context"
        context_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $context_marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-full-context-$scenario-$cold_context.txt")"
        current_hash="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeFullReplyContextHash=\([a-f0-9]*\)$/\1/p' "$results/legacy-restored-full-context-$scenario-$cold_context.txt")"
        [[ "$context_pid" =~ ^[1-9][0-9]*$ && "$context_pid" != "$prior_pid" && "$current_hash" =~ ^[0-9a-f]{64}$ ]]
        if [[ "$cold_context" == true ]]; then [[ "$current_hash" == "$context_hash" ]]; else context_hash="$current_hash"; fi
        prior_pid="$context_pid"
    done
    full_reply_id=""
    for cold_full_reply in false true; do
        full_reply_marker=ordinaryNativeFullReplyCommitPid
        if [[ "$cold_full_reply" == true ]]; then full_reply_marker=ordinaryNativeFullReplyColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        run_case restoredNativeFullReplyCommitRehearsal "$results/legacy-restored-full-reply-$scenario-$cold_full_reply.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7NativeFullReplyCold "$cold_full_reply"
        full_reply_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $full_reply_marker=\\([0-9][0-9]*\\)$/\\1/p" "$results/legacy-restored-full-reply-$scenario-$cold_full_reply.txt")"
        current_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeFullReplyId=\(message-batch-[0-9a-f-]*-0\)$/\1/p' "$results/legacy-restored-full-reply-$scenario-$cold_full_reply.txt")"
        [[ "$full_reply_pid" =~ ^[1-9][0-9]*$ && "$full_reply_pid" != "$prior_pid" && "$current_reply" =~ ^message-batch-[0-9a-f-]{36}-0$ ]]
        if [[ "$cold_full_reply" == true ]]; then [[ "$current_reply" == "$full_reply_id" ]]; else full_reply_id="$current_reply"; fi
        prior_pid="$full_reply_pid"
    done
    full_ui_reply=""
    for cold_full_ui in false true; do
        full_ui_marker=ordinaryNativeFullProviderUiCommitPid
        if [[ "$cold_full_ui" == true ]]; then full_ui_marker=ordinaryNativeFullProviderUiColdPid; fi
        adb shell am force-stop "$app.test"
        adb shell am force-stop "$app"
        klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryNativeFullProviderUiRoundTrip "$results/legacy-restored-full-provider-ui-$scenario-$cold_full_ui.txt" -e p7PriorFixturePid "$prior_pid" -e p7MigratedRotationRollback "$rollback" -e p7FullProviderUiCold "$cold_full_ui"
        full_ui_pid="$(sed -n "s/^INSTRUMENTATION_STATUS: $full_ui_marker=\([0-9][0-9]*\)$/\1/p" "$results/legacy-restored-full-provider-ui-$scenario-$cold_full_ui.txt")"
        current_reply="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeFullProviderUiReplyId=\(message-batch-[0-9a-f-]*-0\)$/\1/p' "$results/legacy-restored-full-provider-ui-$scenario-$cold_full_ui.txt")"
        [[ "$full_ui_pid" =~ ^[1-9][0-9]*$ && "$full_ui_pid" != "$prior_pid" && "$current_reply" =~ ^message-batch-[0-9a-f-]{36}-0$ ]]
        if [[ "$cold_full_ui" == true ]]; then
            [[ "$current_reply" == "$full_ui_reply" ]]
            grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryNativeFullProviderUsageColdVerified=true' "$results/legacy-restored-full-provider-ui-$scenario-$cold_full_ui.txt"
        else full_ui_reply="$current_reply"; fi
        prior_pid="$full_ui_pid"
    done
    if [[ "$scenario" == normal ]]; then
        run_legacy_group_provider "$prior_pid" restored "$rollback" "$scenario"
        prior_pid="$legacy_group_final_pid"
    fi
done


# Separate variable-size migration: no publication or subsequent product writes.
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
run_case legacyNativeSnapshotMigrates105IntoUnpublishedSqlCipher "$results/legacy-dynamic-105-stage.txt"
dynamic_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeLegacyDynamicMigrationPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-dynamic-105-stage.txt")"
[[ "$dynamic_pid" =~ ^[1-9][0-9]*$ ]]
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
run_case legacySealedCandidateReopensAfterProcessDeath "$results/legacy-dynamic-105-cold.txt" -e p7PriorFixturePid "$dynamic_pid" -e p7LegacyDynamicOnly true
dynamic_cold="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeLegacyDynamicColdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-dynamic-105-cold.txt")"
[[ "$dynamic_cold" =~ ^[1-9][0-9]*$ && "$dynamic_cold" != "$dynamic_pid" ]]

# App-owned offline driver, separately from the two historical fault lanes.
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
run_case appOwnedLegacyMigrationDriverStages105WithoutPublication "$results/legacy-app-driver-105-stage.txt"
app_driver_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyMigrationDriverPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-app-driver-105-stage.txt")"
[[ "$app_driver_pid" =~ ^[1-9][0-9]*$ && "$app_driver_pid" != "$dynamic_cold" ]]
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
run_case legacySealedCandidateReopensAfterProcessDeath "$results/legacy-app-driver-105-cold.txt" -e p7PriorFixturePid "$app_driver_pid" -e p7LegacyDynamicOnly true
app_driver_cold="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryNativeLegacyDynamicColdReadbackPid=\([0-9][0-9]*\)$/\1/p' "$results/legacy-app-driver-105-cold.txt")"
[[ "$app_driver_cold" =~ ^[1-9][0-9]*$ && "$app_driver_cold" != "$app_driver_pid" ]]
echo "P7_SIGNED_APP_LEGACY_DRIVER_COLD_VERIFIED"

# Native existing-store UI: real old source and secure prompt, separate
# stage, publication and cold readback processes. Original data retained.
adb shell am force-stop "$app.test"
adb shell am force-stop "$app"
adb shell pm clear "$app" | tr -d '\r' | grep -Fxq Success
legacy_ui_prior="$app_driver_cold";legacy_ui_source=none;legacy_ui_receipt=none;legacy_ui_head=none;legacy_ui_db=none
for legacy_ui_phase in stage publish cold;do
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    log="$results/legacy-app-ui-$legacy_ui_phase.txt"
    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryAppLegacyMigrationUiStagePublishCold "$log" -e p7PriorFixturePid "$legacy_ui_prior" -e p7LegacyUiPhase "$legacy_ui_phase" -e p7LegacyUiSource "$legacy_ui_source" -e p7LegacyUiReceipt "$legacy_ui_receipt" -e p7LegacyUiHead "$legacy_ui_head" -e p7LegacyUiDb "$legacy_ui_db"
    next_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyUiPid=\([0-9]*\)$/\1/p' "$log")"
    next_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyUiSource=\([0-9a-f]*\)$/\1/p' "$log")"
    next_receipt="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyUiReceipt=\([0-9a-f]*\)$/\1/p' "$log")"
    next_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyUiHead=\([a-z0-9]*\)$/\1/p' "$log")"
    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyUiDb=\([a-z0-9]*\)$/\1/p' "$log")"
    [[ "$next_pid" =~ ^[1-9][0-9]*$ && "$next_pid" != "$legacy_ui_prior" && "$next_source" =~ ^[0-9a-f]{64}$ && "$next_receipt" =~ ^[0-9a-f]{64}$ ]]
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAppLegacyUiPhase=$legacy_ui_phase" "$log"
    grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAppLegacyUiSourcePreserved=true' "$log"
    if [[ "$legacy_ui_phase" == stage ]];then [[ "$next_head" == none && "$next_db" == none ]]
    else
        [[ "$next_source" == "$legacy_ui_source" && "$next_receipt" == "$legacy_ui_receipt" && "$next_head" =~ ^[0-9a-f]{64}$ && "$next_db" =~ ^[0-9a-f]{64}$ ]]
        if [[ "$legacy_ui_phase" == cold ]];then [[ "$next_head" == "$legacy_ui_head" && "$next_db" == "$legacy_ui_db" ]];fi
    fi
    legacy_ui_prior="$next_pid";legacy_ui_source="$next_source";legacy_ui_receipt="$next_receipt";legacy_ui_head="$next_head";legacy_ui_db="$next_db"
done
echo "P7_SIGNED_NATIVE_LEGACY_UI_STAGE_PUBLISH_COLD_VERIFIED"

# Activation of the published 105-message migration, not a fresh fixture.
for legacy_activation_cold in false true;do
    adb shell am force-stop "$app.test"
    adb shell am force-stop "$app"
    log="$results/legacy-app-activation-$legacy_activation_cold.txt"
    klass=com.yubin.formyself.KanataP7OrdinaryCapacitorChatTest run_case ordinaryAppLegacyMigrationNativeActivateAndCold "$log" -e p7PriorFixturePid "$legacy_ui_prior" -e p7LegacyActivationCold "$legacy_activation_cold" -e p7LegacyUiSource "$legacy_ui_source" -e p7LegacyUiReceipt "$legacy_ui_receipt" -e p7LegacyUiHead "$legacy_ui_head" -e p7LegacyUiDb "$legacy_ui_db"
    next_pid="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationPid=\([0-9]*\)$/\1/p' "$log")"
    next_source="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationSource=\([0-9a-f]*\)$/\1/p' "$log")"
    next_receipt="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationReceipt=\([0-9a-f]*\)$/\1/p' "$log")"
    next_head="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationHead=\([0-9a-f]*\)$/\1/p' "$log")"
    next_db="$(sed -n 's/^INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationDb=\([0-9a-f]*\)$/\1/p' "$log")"
    [[ "$next_pid" =~ ^[1-9][0-9]*$ && "$next_pid" != "$legacy_ui_prior" && "$next_source" == "$legacy_ui_source" && "$next_receipt" == "$legacy_ui_receipt" && "$next_head" == "$legacy_ui_head" && "$next_db" =~ ^[0-9a-f]{64}$ ]]
    grep -Fxq "INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationCold=$legacy_activation_cold" "$log"
    if [[ "$legacy_activation_cold" == true ]];then
        [[ "$next_db" == "$legacy_ui_db" ]]
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationRead105=true' "$log"
        grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAppLegacyActivationSharedRead=true' "$log"
    fi
    legacy_ui_prior="$next_pid";legacy_ui_db="$next_db"
done
echo "P7_SIGNED_NATIVE_LEGACY_ACTIVATION_READ105_COLD_VERIFIED"



echo "P7_CI_LEGACY_SUITE_COMPLETE"
