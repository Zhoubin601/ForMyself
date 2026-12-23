#!/usr/bin/env bash
set -euo pipefail

results="$PWD/p7-ordinary-fence-results"
mkdir -p "$results"
cd android
bash ./gradlew --no-daemon --max-workers=2 -PkanataOrdinaryEnrollmentRehearsal=true :app:assembleDebug :app:assembleDebugAndroidTest
cd ..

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
    adb shell am instrument -w -r -e class "$klass#$method" \
        -e p7DisposableOrdinaryEmulator true "$@" "$runner" | tr -d '\r' | tee "$log"
    grep -Fxq 'OK (1 test)' "$log"
    grep -Fxq 'INSTRUMENTATION_CODE: -1' "$log"
    ! grep -Eq '^(FAILURES|INSTRUMENTATION_FAILED:|INSTRUMENTATION_ABORTED:)' "$log"
}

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
