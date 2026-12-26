#!/usr/bin/env bash
set -euo pipefail
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 34 ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.product.name | tr -d '\r')" == sdk_gphone* ]]
app=com.yubin.formyself
apk=android/app/build/outputs/apk/debug/app-debug.apk
companion=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
mkdir -p p7-normal-authority-results
sha256sum "$apk" "$companion" | tee p7-normal-authority-results/apks-sha256.txt
adb install -t "$apk"
adb install -t "$companion"
timeout --kill-after=20s 5m adb shell am instrument -w -r -e p7DisposableOrdinaryEmulator true     -e class "$app.KanataP7OrdinaryCapacitorChatTest#ordinaryUnverifiedAuthorityMountsNoLegacyAuth" "$app.test/androidx.test.runner.AndroidJUnitRunner"     | tr -d '\r' | tee p7-normal-authority-results/blocked-ui.txt
grep -Fxq 'OK (1 test)' p7-normal-authority-results/blocked-ui.txt
grep -Fxq 'INSTRUMENTATION_STATUS: ordinaryAuthorityBlockedUiNoLegacyMount=true' p7-normal-authority-results/blocked-ui.txt
grep -Eq '^INSTRUMENTATION_STATUS: ordinaryAuthorityBlockedUiNativePid=[1-9][0-9]*$' p7-normal-authority-results/blocked-ui.txt
