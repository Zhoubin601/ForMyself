#!/usr/bin/env bash
set -euo pipefail
# Disposable CI emulator only. Never target a connected phone.
[[ "${GITHUB_ACTIONS:-}" == true ]]
mapfile -t devices < <(adb devices | awk '$2=="device"{print $1}')
[[ "${#devices[@]}" == 1 && "${devices[0]}" == emulator-* ]]
export ANDROID_SERIAL="${devices[0]}"
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 34 ]]
app=com.yubin.formyself
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
cls="$app.KanataP7ProductEnrollmentUiTest#productFreshAndCold"
out=p7-product-enrollment-results
mkdir -p "$out"
apk=android/app/build/outputs/apk/debug/app-debug.apk
testapk=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$apk" "$testapk" > "$out/apk-sha256.txt"
adb install -r "$apk"
adb install -r "$testapk"
adb shell pm clear "$app"
adb shell am instrument -w -r -e class "$cls" -e p7DisposableProductEmulator true "$runner" | tee "$out/fresh.txt"
grep -q 'OK (1 test)' "$out/fresh.txt"
grep -q 'productExactSourceReadback=true' "$out/fresh.txt"
grep -q 'productCold=false' "$out/fresh.txt"
pid=$(sed -n 's/^INSTRUMENTATION_STATUS: productPid=//p' "$out/fresh.txt" | tr -d '\r' | tail -1)
conv=$(sed -n 's/^INSTRUMENTATION_STATUS: productConversation=//p' "$out/fresh.txt" | tr -d '\r' | tail -1)
message=$(sed -n 's/^INSTRUMENTATION_STATUS: productMessageId=//p' "$out/fresh.txt" | tr -d '\r' | tail -1)
[[ "$pid" =~ ^[0-9]+$ && "$conv" =~ ^[a-zA-Z0-9_-]{1,128}$ && "$message" =~ ^[a-f0-9-]{36}$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$cls" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$pid" -e p7ProductConversation "$conv" -e p7ProductMessageId "$message" "$runner" | tee "$out/cold.txt"
grep -q 'OK (1 test)' "$out/cold.txt"
grep -q 'productExactSourceReadback=true' "$out/cold.txt"
grep -q 'productCold=true' "$out/cold.txt"
grep -Fq "productMessageId=$message" "$out/cold.txt"
