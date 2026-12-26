#!/usr/bin/env bash
set -euo pipefail
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 34 ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.product.name | tr -d '\r')" == sdk_gphone* ]]
[[ "$(adb shell getprop ro.hardware | tr -d '\r')" =~ ^(ranchu|goldfish)$ ]]
app=com.yubin.formyself
apk=android/app/build/outputs/apk/debug/app-debug.apk
companion=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
results=p7-large-legacy-query-results
mkdir -p "$results"
sha256sum "$apk" "$companion" | tee "$results/apks-sha256.txt"
adb install -t "$apk"
adb install -t "$companion"
# Brand-new, synthetic API34 emulator only. No user device/data or release APK.
prior=1;source=none;receipt=none;head=none;db=none
mark(){ sed -n "s/^INSTRUMENTATION_STATUS: $1=\(.*\)$/\1/p" "$2"; }
for phase in stage publish cold;do
    adb shell am force-stop "$app.test";adb shell am force-stop "$app"
    log="$results/$phase.txt"
    timeout --kill-after=20s 10m adb shell am instrument -w -r -e p7DisposableOrdinaryEmulator true \
      -e class "$app.KanataP7OrdinaryCapacitorChatTest#ordinaryAppLegacyMigrationUiStagePublishCold" \
      -e p7LegacyUiLargeQuery true -e p7PriorFixturePid "$prior" -e p7LegacyUiPhase "$phase" \
      -e p7LegacyUiSource "$source" -e p7LegacyUiReceipt "$receipt" -e p7LegacyUiHead "$head" -e p7LegacyUiDb "$db" \
      "$app.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$log"
    grep -Fxq 'OK (1 test)' "$log"
    np="$(mark ordinaryAppLegacyUiPid "$log")";ns="$(mark ordinaryAppLegacyUiSource "$log")";nr="$(mark ordinaryAppLegacyUiReceipt "$log")"
    nh="$(mark ordinaryAppLegacyUiHead "$log")";nd="$(mark ordinaryAppLegacyUiDb "$log")"
    [[ "$np" =~ ^[1-9][0-9]*$ && "$np" != "$prior" && "$ns" =~ ^[0-9a-f]{64}$ && "$nr" =~ ^[0-9a-f]{64}$ ]]
    [[ "$(mark ordinaryAppLegacyUiPhase "$log")" == "$phase" && "$(mark ordinaryAppLegacyUiLargeQuery "$log")" == true && "$(mark ordinaryAppLegacyUiSourcePreserved "$log")" == true ]]
    if [[ "$phase" == stage ]];then
        [[ "$nh" == none && "$nd" == none ]]
        # The exact app PID must have actually completed a framed SQL readback.
        adb logcat -d --pid="$np" -s P7MigrationQuery:I '*:S' | grep -E 'P7_MIGRATION_QUERY_FRAMED_READBACK rows=50$' | tee "$results/framed-readback.txt"
        [[ -s "$results/framed-readback.txt" ]]
    else
        [[ "$ns" == "$source" && "$nr" == "$receipt" && "$nh" =~ ^[0-9a-f]{64}$ && "$nd" =~ ^[0-9a-f]{64}$ ]]
        if [[ "$phase" == cold ]];then [[ "$nh" == "$head" && "$nd" == "$db" ]];fi
    fi
    prior="$np";source="$ns";receipt="$nr";head="$nh";db="$nd"
done
echo P7_SIGNED_LARGE_MIGRATION_QUERY_COLD_VERIFIED
