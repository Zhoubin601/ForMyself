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

# A separate disposable install of the same actual product APK: real source
# fixture only resides in instrumentation, never in the product package.
adb shell am force-stop "$app"
adb shell pm clear "$app"
migration="$app.KanataP7ProductEnrollmentUiTest#productLegacyMigrationAndCold"
adb shell am instrument -w -r -e class "$migration" -e p7DisposableProductEmulator true "$runner" | tee "$out/migration.txt"
grep -q 'OK (1 test)' "$out/migration.txt"
grep -q 'productMigrationExact105Preserved=true' "$out/migration.txt"
mpid=$(sed -n 's/^INSTRUMENTATION_STATUS: productMigrationPid=//p' "$out/migration.txt" | tr -d '\r' | tail -1)
[[ "$mpid" =~ ^[0-9]+$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$migration" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$mpid" "$runner" | tee "$out/migration-cold.txt"
grep -q 'OK (1 test)' "$out/migration-cold.txt"
grep -q 'productMigrationCold=true' "$out/migration-cold.txt"
grep -q 'productMigrationExact105Preserved=true' "$out/migration-cold.txt"

# Product migration fixture now has a real active DB and nonempty vault. Rotate
# via actual native Settings, then independently reauthenticate the new password.
adb shell am force-stop "$app"
rotation="$app.KanataP7ProductEnrollmentUiTest#productRotationAfterMigration"
adb shell am instrument -w -r -e class "$rotation" -e p7DisposableProductEmulator true "$runner" | tee "$out/rotation.txt"
grep -q 'OK (1 test)' "$out/rotation.txt"
grep -q 'productRotationAuthVaultSqliteVerified=true' "$out/rotation.txt"
rpid=$(sed -n 's/^INSTRUMENTATION_STATUS: productRotationPid=//p' "$out/rotation.txt" | tr -d '\r' | tail -1)
[[ "$rpid" =~ ^[0-9]+$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$rotation" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$rpid" "$runner" | tee "$out/rotation-cold.txt"
grep -q 'OK (1 test)' "$out/rotation-cold.txt"
grep -q 'productRotationCold=true' "$out/rotation-cold.txt"
grep -q 'productRotationAuthVaultSqliteVerified=true' "$out/rotation-cold.txt"

# Actual product directory UI on the same authenticated, migrated and rotated DB.
adb shell am force-stop "$app"
directory="$app.KanataP7ProductEnrollmentUiTest#productDirectoryAfterRotation"
adb shell am instrument -w -r -e class "$directory" -e p7DisposableProductEmulator true "$runner" | tee "$out/directory.txt"
grep -q 'OK (1 test)' "$out/directory.txt"
grep -q 'productDirectoryExactRename=true' "$out/directory.txt"
dpid=$(sed -n 's/^INSTRUMENTATION_STATUS: productDirectoryPid=//p' "$out/directory.txt" | tr -d '\r' | tail -1)
dworld=$(sed -n 's/^INSTRUMENTATION_STATUS: productDirectoryWorld=//p' "$out/directory.txt" | tr -d '\r' | tail -1)
[[ "$dpid" =~ ^[0-9]+$ && "$dworld" =~ ^[0-9a-f-]{36}$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$directory" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$dpid" -e p7ProductWorld "$dworld" "$runner" | tee "$out/directory-cold.txt"
grep -q 'OK (1 test)' "$out/directory-cold.txt"
grep -q 'productDirectoryCold=true' "$out/directory-cold.txt"
grep -q 'productDirectoryExactRename=true' "$out/directory-cold.txt"

# Actual product native system picker, two authentications and independent card readback.
adb shell am force-stop "$app"
card="$app.KanataP7ProductEnrollmentUiTest#productNativeCardAfterDirectory"
adb shell am instrument -w -r -e class "$card" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-card.txt"
grep -q 'OK (1 test)' "$out/product-card.txt"
grep -q 'productCardExactReadback=true' "$out/product-card.txt"
cpid=$(sed -n 's/^INSTRUMENTATION_STATUS: productCardPid=//p' "$out/product-card.txt" | tr -d '\r' | tail -1)
[[ "$cpid" =~ ^[0-9]+$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$card" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$cpid" "$runner" | tee "$out/product-card-cold.txt"
grep -q 'OK (1 test)' "$out/product-card-cold.txt"
grep -q 'productCardCold=true' "$out/product-card-cold.txt"
grep -q 'productCardExactReadback=true' "$out/product-card-cold.txt"

# Authenticated native product message change and group policy cold readback.
adb shell am force-stop "$app"
controls="$app.KanataP7ProductEnrollmentUiTest#productMessageAndGroupControls"
adb shell am instrument -w -r -e class "$controls" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-controls.txt"
grep -q 'OK (1 test)' "$out/product-controls.txt"
grep -q 'productControlsExactReadback=true' "$out/product-controls.txt"
control_value(){ sed -n "s/^INSTRUMENTATION_STATUS: $1=//p" "$out/product-controls.txt" | tr -d '\r' | tail -1; }
pid=$(control_value productControlsPid);mid=$(control_value productControlsMessage);gid=$(control_value productControlsGroup)
mrev=$(control_value productControlsMessageRevision);grev=$(control_value productControlsGroupRevision)
[[ "$pid" =~ ^[0-9]+$ && "$mid" =~ ^[A-Za-z0-9._:-]+$ && "$gid" =~ ^[A-Za-z0-9._:-]+$ && "$mrev" =~ ^[0-9]+$ && "$grev" =~ ^[0-9]+$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$controls" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$pid" -e p7ProductMessage "$mid" -e p7ProductGroup "$gid" -e p7ProductMessageRevision "$mrev" -e p7ProductGroupRevision "$grev" "$runner" | tee "$out/product-controls-cold.txt"
grep -q 'OK (1 test)' "$out/product-controls-cold.txt"
grep -q 'productControlsCold=true' "$out/product-controls-cold.txt"
grep -q 'productControlsExactReadback=true' "$out/product-controls-cold.txt"

# Actual product life binding/read permission and independent world switches/policy.
adb shell am force-stop "$app"
policy="$app.KanataP7ProductEnrollmentUiTest#productLifeAndActivityPolicy"
adb shell am instrument -w -r -e class "$policy" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-policy.txt"
grep -q 'OK (1 test)' "$out/product-policy.txt"
grep -q 'productPolicyExactReadback=true' "$out/product-policy.txt"
ppid=$(sed -n 's/^INSTRUMENTATION_STATUS: productPolicyPid=//p' "$out/product-policy.txt" | tr -d '\r' | tail -1)
[[ "$ppid" =~ ^[0-9]+$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$policy" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$ppid" "$runner" | tee "$out/product-policy-cold.txt"
grep -q 'OK (1 test)' "$out/product-policy-cold.txt"
grep -q 'productPolicyCold=true' "$out/product-policy-cold.txt"
grep -q 'productPolicyExactReadback=true' "$out/product-policy-cold.txt"

# No configured provider in disposable migrated fixture: explicit life insight
# must stop before any network or attempt insertion.
adb shell am force-stop "$app"
insight="$app.KanataP7ProductEnrollmentUiTest#productLifeInsightWithoutProviderRefusesBeforeDispatch"
adb shell am instrument -w -r -e class "$insight" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-life-no-provider.txt"
grep -q 'OK (1 test)' "$out/product-life-no-provider.txt"
grep -q 'productLifeNoProviderNoAttempt=true' "$out/product-life-no-provider.txt"

adb shell am force-stop "$app"
rule="$app.KanataP7ProductEnrollmentUiTest#productRuleWorldNeverDispatchesModel"
adb shell am instrument -w -r -e class "$rule" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-rule-no-model.txt"
grep -q 'OK (1 test)' "$out/product-rule-no-model.txt"
grep -q 'productRuleDisabledNoAttempt=true' "$out/product-rule-no-model.txt"

adb shell am force-stop "$app"
organizer="$app.KanataP7ProductEnrollmentUiTest#productOrganizerMissingProviderKeepsOriginals"
adb shell am instrument -w -r -e class "$organizer" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-organizer-no-provider.txt"
grep -q 'OK (1 test)' "$out/product-organizer-no-provider.txt"
grep -q 'productOrganizerOriginalsAndUsagePreserved=true' "$out/product-organizer-no-provider.txt"

adb shell am force-stop "$app"
history="$app.KanataP7ProductEnrollmentUiTest#productHistoryCorrectionAndCold"
adb shell am instrument -w -r -e class "$history" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-history.txt"
grep -q 'OK (1 test)' "$out/product-history.txt"
grep -q 'productHistoryVerified=true' "$out/product-history.txt"
history_value(){ sed -n "s/^INSTRUMENTATION_STATUS: $1=//p" "$out/product-history.txt" | tr -d '\r' | tail -1; }
hpid=$(history_value productHistoryPid);hworld=$(history_value productEventWorld);hevent=$(history_value productEventId);hrev=$(history_value productEventRevision)
[[ "$hpid" =~ ^[0-9]+$ && "$hworld" =~ ^[A-Za-z0-9._:-]+$ && "$hevent" =~ ^[A-Za-z0-9._:-]+$ && "$hrev" =~ ^[0-9]+$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$history" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$hpid" -e p7ProductEventWorld "$hworld" -e p7ProductEventId "$hevent" -e p7ProductEventRevision "$hrev" "$runner" | tee "$out/product-history-cold.txt"
grep -q 'OK (1 test)' "$out/product-history-cold.txt"
grep -q 'productHistoryCold=true' "$out/product-history-cold.txt"
grep -q 'productHistoryVerified=true' "$out/product-history-cold.txt"

adb shell am force-stop "$app"
autonomous="$app.KanataP7ProductEnrollmentUiTest#productDisabledAutonomyAndContactNoDispatch"
adb shell am instrument -w -r -e class "$autonomous" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-autonomy-contact-disabled.txt"
grep -q 'OK (1 test)' "$out/product-autonomy-contact-disabled.txt"
grep -q 'productAutonomyContactDisabledNoDispatch=true' "$out/product-autonomy-contact-disabled.txt"

# Existing real Auth and native SQLite session; password-vault slots are
# atomically edited, and an independent process authenticates/readbacks.
adb shell am force-stop "$app"
vault="$app.KanataP7ProductEnrollmentUiTest#productVaultActualSlotsAndColdReadback"
adb shell am instrument -w -r -e class "$vault" -e p7DisposableProductEmulator true "$runner" | tee "$out/product-vault.txt"
grep -q 'OK (1 test)' "$out/product-vault.txt"
grep -q 'productVaultExactReadback=true' "$out/product-vault.txt"
vpid=$(sed -n 's/^INSTRUMENTATION_STATUS: productVaultPid=//p' "$out/product-vault.txt" | tr -d '\r' | tail -1)
[[ "$vpid" =~ ^[0-9]+$ ]]
adb shell am force-stop "$app"
adb shell am instrument -w -r -e class "$vault" -e p7DisposableProductEmulator true -e p7ProductCold true \
  -e p7ProductPriorPid "$vpid" "$runner" | tee "$out/product-vault-cold.txt"
grep -q 'OK (1 test)' "$out/product-vault-cold.txt"
grep -q 'productVaultCold=true' "$out/product-vault-cold.txt"
grep -q 'productVaultExactReadback=true' "$out/product-vault-cold.txt"
