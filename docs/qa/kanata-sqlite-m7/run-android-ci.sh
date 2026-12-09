#!/usr/bin/env bash
set -euo pipefail

# Only a fresh, hosted QA emulator is authorized. Gradle connected tests may uninstall their APK.
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]] || { echo 'M7 requires GitHub-hosted synthetic CI'; exit 1; }
# The workflow creates this directory before checkout/boot so early failures have an artifact.
OUT="${RUNNER_TEMP:?}/m7-android"
mkdir -p "$OUT"
stage=identity
cleanup_assets=0
finish() {
  local rc=$?
  if (( cleanup_assets )); then
    rm -f -- "$ASSET" "$WRITE_ASSET" "$REPO_ASSET" || rc=1
  fi
  printf 'exitCode=%s\nstage=%s\n' "$rc" "$stage" > "$OUT/runner-status.txt"
  if (( rc != 0 )); then echo "M7 Android failed at $stage (exit $rc)" >&2; fi
  exit "$rc"
}
trap finish EXIT
printf '%s\n' 'IN_PROGRESS: emulator script entered' > "$OUT/runner-status.txt"
printf '%s\n' 'FAILED_OR_INCOMPLETE: guest environment not yet validated; see runner-status and raw captures' > "$OUT/environment-status.txt"
BASELINE=d3eba68af5ed184dcc3a082394af28b2a84f57d3
R2_BASELINE=c7193247024744627fa29f436c5324d42b1f076e
R3_BASELINE=09a1fcca98445a34a59d985c1ca8cc14b41a9034
R4_BASELINE=88cc762f3fc6e5e902e9b02ba0a23804364c0450
R6_BASELINE=68f58a7bb4e9adad95f97e53598ebffd2f726d60
R7_BASELINE=1c288dfb99203e14d18fdc561dce91fc6bcc9293
CANDIDATE=$(git rev-parse HEAD)
printf 'candidate=%s\nr6Baseline=%s\nr7Baseline=%s\n' "$CANDIDATE" "$R6_BASELINE" "$R7_BASELINE" > "$OUT/environment-candidate.txt"
git merge-base --is-ancestor "$BASELINE" "$CANDIDATE"
git merge-base --is-ancestor "$R2_BASELINE" "$CANDIDATE"
git merge-base --is-ancestor "$R3_BASELINE" "$CANDIDATE"
git merge-base --is-ancestor "$R4_BASELINE" "$CANDIDATE"
git merge-base --is-ancestor "$R6_BASELINE" "$CANDIDATE"
git merge-base --is-ancestor "$R7_BASELINE" "$CANDIDATE"
[[ "$CANDIDATE" == "${GITHUB_SHA:?}" ]]
ASSET=docs/qa/kanata-sqlite-m6/portable/m7-message-queries.json
WRITE_ASSET=docs/qa/kanata-sqlite-m6/portable/m7-write-queries.json
REPO_ASSET=tests/fixtures/m7-repository-probe.js
[[ ! -e "$ASSET" && ! -e "$WRITE_ASSET" && ! -e "$REPO_ASSET" ]]
cleanup_assets=1

stage=device-selection
timeout 20s adb devices > "$OUT/adb-devices.txt" 2> "$OUT/adb-devices.stderr.txt"
mapfile -t devices < <(awk '$2=="device" {print $1}' "$OUT/adb-devices.txt")
[[ ${#devices[@]} == 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]] || { echo 'M7 requires exactly one hosted emulator'; exit 1; }
export ANDROID_SERIAL="${devices[0]}"
printf '%s\n' "$ANDROID_SERIAL" > "$OUT/guest-serial.txt"

# Raw guest output is collected before asset generation or any benchmark. Keep
# stderr and each command's exit status even if one capture fails or is partial.
stage=guest-environment
: > "$OUT/guest-command-exits.txt"
capture_guest() {
  local name=$1 rc=0
  shift
  timeout 20s adb -s "$ANDROID_SERIAL" shell "$@" > "$OUT/guest-$name.txt" 2> "$OUT/guest-$name.stderr.txt" || rc=$?
  printf '%s=%s\n' "$name" "$rc" >> "$OUT/guest-command-exits.txt"
}
capture_guest meminfo cat /proc/meminfo
capture_guest getprop getprop
capture_guest uname uname -a
capture_guest cpu-online cat /sys/devices/system/cpu/online
# Keep both independent receipts even when the unchanged R6 memory gate fails.
environment_rc=0
python3 docs/qa/kanata-sqlite-m7/validate_android_environment.py "$OUT" "$CANDIDATE" 2>&1 | tee "$OUT/environment-validation.log" || environment_rc=$?
stage=emulator-launch-proof
launch_rc=0
PYTHONDONTWRITEBYTECODE=1 python3 docs/qa/kanata-sqlite-m7/emulator_launch_evidence.py postboot "$OUT" "$CANDIDATE" 2>&1 | tee "$OUT/emulator-launch-validation.log" || launch_rc=$?
stage=empty-emulator-guard
timeout 20s adb shell pm list packages > "$OUT/guest-packages.txt" 2> "$OUT/guest-packages.stderr.txt"
packages=$(tr -d '\r' < "$OUT/guest-packages.txt")
if grep -Eq '^package:com\.yubin\.formyself($|\.)' <<< "$packages"; then
  echo 'M7 requires an empty synthetic emulator; refusing existing app installation'; exit 1
fi

# Read boot diagnostics only after the existing empty-emulator guard. These are
# diagnostic captures, not substitutions for the required guest/launch gates.
stage=boot-diagnostics
: > "$OUT/guest-boot-diagnostic-exits.txt"
capture_boot_diagnostic() {
  local name=$1 rc=0
  shift
  timeout 20s adb -s "$ANDROID_SERIAL" shell "$@" > "$OUT/guest-$name.txt" 2> "$OUT/guest-$name.stderr.txt" || rc=$?
  printf '%s=%s\n' "$name" "$rc" >> "$OUT/guest-boot-diagnostic-exits.txt"
}
capture_boot_diagnostic boot-logcat logcat -d -b all -v threadtime
capture_boot_diagnostic activity-settings dumpsys activity settings
capture_boot_diagnostic swaps cat /proc/swaps
stage=environment-gates
(( environment_rc == 0 && launch_rc == 0 ))
printf '%s\n' 'PASS: R6 guest and R7 official lowram launch gates; supplemental hosted evidence only' > "$OUT/environment-status.txt"

stage=asset-generation
# Reuse the existing M6 source set, including the actual schema and portable assets.
node --input-type=module - "$ASSET" <<'JS'
import {writeFileSync} from 'node:fs';
import {messageQueries,messageWrites} from './src/features/chat/storage/sqlite/kanataRepositorySql.js';
const keys=['recentTranscript','olderTranscript','startingAtTranscript','transcriptAnchor','count'];
const out=Object.fromEntries(keys.map(k=>[k,messageQueries[k]]));
if(Object.values(out).some(v=>typeof v!=='string')||typeof messageWrites.insert!=='string')throw Error('M7_QUERY_CATALOG_CHANGED');
writeFileSync(process.argv[2],JSON.stringify({...out,insert:messageWrites.insert})+'\n',{flag:'wx'});
JS
cp "$ASSET" "$OUT/query-catalog.json"
# Use the checked-out SQL exports, not hand-copied versions of candidate statements.
node --input-type=module - "$WRITE_ASSET" <<'JS'
import {writeFileSync} from 'node:fs';
import {messageQueries,messageWrites} from './src/features/chat/storage/sqlite/kanataRepositorySql.js';
import {messageSnapshotDdl,messageSnapshotQueries,messageSnapshotWrites} from './src/features/chat/storage/sqlite/kanataMessageSnapshot.js';
const out={count:messageQueries.count,getTranscript:messageQueries.getTranscript,
  insert:messageWrites.insert,revise:messageWrites.revise,redact:messageWrites.redact,
  auditDdl:messageSnapshotDdl[0],auditSupport:messageSnapshotQueries[0],auditStage:messageSnapshotWrites[0],
  revisionAudit:messageSnapshotWrites[1],auditClear:messageSnapshotWrites[3]};
if(Object.values(out).some(v=>typeof v!=='string'||!v.length)||messageSnapshotWrites.length!==4||messageSnapshotDdl.length!==1)throw Error('M7_WRITE_CATALOG_CHANGED');
writeFileSync(process.argv[2],JSON.stringify(out)+'\n',{flag:'wx'});
JS
cp "$WRITE_ASSET" "$OUT/write-query-catalog.json"
# Generate the probe in androidTest assets only (existing tests/fixtures source set).
# All rounds use the very same APKs, bundle bytes and per-scale fixture recipe.
node docs/qa/kanata-sqlite-m7/build-repository-probe.mjs "$CANDIDATE" "$REPO_ASSET" "$OUT/repository-manifest.json"
cp "$REPO_ASSET" "$OUT/repository-probe.js"
{
  printf 'baseline=%s\nr2Baseline=%s\nr3Baseline=%s\nr4Baseline=%s\nr6Baseline=%s\nr7Baseline=%s\ncandidate=%s\n' "$BASELINE" "$R2_BASELINE" "$R3_BASELINE" "$R4_BASELINE" "$R6_BASELINE" "$R7_BASELINE" "$CANDIDATE"
  printf '%s\n' 'Guest environment proof (separate from host statistics):'
  sed 's/^/expected: /' "$OUT/environment-expected.txt"
  cat "$OUT/environment-result.json"
  cat "$OUT/emulator-launch-postboot.json"
  cat "$OUT/guest-boot-diagnostic-exits.txt"
  printf '%s\n' 'Host statistics follow later; free -m is host RAM, not guest MemTotal.'
  git rev-parse 'HEAD^{tree}'
  git status --short
  sha256sum docs/qa/kanata-sqlite-m7/validate_android_environment.py \
    docs/qa/kanata-sqlite-m7/emulator_launch_evidence.py \
    package-lock.json "$ASSET" "$WRITE_ASSET" "$REPO_ASSET" "$OUT/repository-manifest.json" \
    docs/qa/kanata-sqlite-m7/build-repository-probe.mjs \
    docs/qa/kanata-sqlite-m7/repository-probe.mjs \
    docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM7RepositoryCapacityTest.java \
    tests/helpers/kanataSqliteM2Fixture.js tests/helpers/kanataSqliteFixture.js \
    docs/qa/kanata-sqlite-m4/fixture.mjs \
    src/application/kanataSqliteCandidate.js \
    src/features/chat/storage/sqlite/kanataMessageRepository.js \
    src/platform/storage/androidKanataSqliteDriver.js \
    android/app/src/main/java/com/yubin/formyself/KanataSqlitePlugin.java \
    src/features/chat/storage/sqlite/kanataRepositorySql.js \
    src/features/chat/storage/sqlite/kanataMessageSnapshot.js \
    docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM7WriteCapacityTest.java \
    docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM6SyntheticDataset.java \
    docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM604WebViewRotationE2ETest.java \
    docs/qa/kanata-sqlite-m6/androidTest/com/yubin/formyself/KanataM7RotationEvidence.java \
    src/platform/storage/restoreStateQaProbe.js
  node --version; java -version; uname -a; lscpu; free -m; df -T .
  adb version; adb shell getprop; adb shell cat /proc/cpuinfo; adb shell cat /proc/meminfo
  adb shell df -k /data; adb shell dumpsys battery; adb shell dumpsys thermalservice || true
  adb shell dumpsys webviewupdate
} > "$OUT/environment.txt" 2>&1

stage=stabilization
# Stabilization follows the existing M6 entry point rather than relying on boot-completed alone.
deadline=$((SECONDS + 120)); stable=0; previous=''
while (( SECONDS < deadline )); do
  pid=$(timeout 10s adb shell pidof system_server | tr -d '\r' || true)
  service=$(timeout 10s adb shell service check package | tr -d '\r' || true)
  if [[ -n "$pid" && "$pid" == "$previous" && "$service" == 'Service package: found' ]]; then
    stable=$((stable + 1)); else stable=0; fi
  if (( stable >= 3 )); then break; fi
  previous=$pid; sleep 5
done
(( stable >= 3 ))
adb logcat -G 16M || true

stage=build
GRADLE=(bash ./gradlew --no-daemon --max-workers=2 -Dorg.gradle.jvmargs=-Xmx1536m -Pkotlin.compiler.execution.strategy=in-process -PkanataM2Synthetic=true -PkanataM6Synthetic=true)
(
  cd android
  "${GRADLE[@]}" :app:assembleDebug :app:assembleDebugAndroidTest
) 2>&1 | tee "$OUT/build.log"
APK=android/app/build/outputs/apk/debug/app-debug.apk
TEST_APK=android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
sha256sum "$APK" "$TEST_APK" > "$OUT/apk.sha256"

# Keep the existing Gradle connected test entry point; require actual raw rows on every run.
# Separate invocations give independent rotation test processes; no pm clear on a user device.
failed=0
# Gradle normally uninstalls between invocations. If it leaves the isolated app
# installed, only reset the exact synthetic package from this build. Initial
# hosted/emulator/empty-package guards above are still mandatory.
reset_repository_sandbox() {
  local pkg=com.yubin.formyself.m2qa installed remote actual expected
  installed=$(adb shell pm list packages "$pkg" | tr -d '\r') || return 1
  if ! grep -Fxq "package:$pkg" <<< "$installed"; then
    echo "Fresh synthetic package absent"
    return 0
  fi
  remote=$(adb shell pm path "$pkg" | tr -d '\r') || return 1
  [[ "$remote" =~ ^package:/data/app/[A-Za-z0-9_~./=+-]+/base\.apk$ ]] || return 1
  remote=${remote#package:}
  actual=$(adb shell sha256sum "$remote" | tr -d '\r') || return 1
  expected=$(sha256sum "$APK") || return 1
  [[ "${actual%% *}" == "${expected%% *}" ]] || return 1
  [[ "$(adb shell pm clear "$pkg" | tr -d '\r')" == Success ]] || return 1
  echo "Verified candidate synthetic package reset"
}
run_test() {
  local name=$1 classes=$2 dir="$OUT/$1" status=0
  mkdir "$dir"
  local -a evidence_args=()
  if [[ "$name" == rotation-* ]]; then
    local token scale=$3
    [[ "$scale" == 1000 || "$scale" == 10000 || "$scale" == 100000 ]]
    token="$CANDIDATE:$name:$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
    printf '%s\n' "$token" > "$dir/rotation-token.txt"
    evidence_args+=("-Pandroid.testInstrumentationRunnerArguments.m7RotationEvidenceToken=$token"
      "-Pandroid.testInstrumentationRunnerArguments.m7RotationScale=$scale")
  elif [[ "$name" == write-* ]]; then
    local token scale=$3
    [[ "$scale" == 1000 || "$scale" == 10000 || "$scale" == 100000 ]]
    [[ "$name" == "write-$scale" ]]
    token="$CANDIDATE:$name:$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
    printf '%s\n' "$token" > "$dir/write-token.txt"
    evidence_args+=("-Pandroid.testInstrumentationRunnerArguments.m7WriteEvidenceToken=$token")
  elif [[ "$name" == repository-* ]]; then
    local token scale=$3 round=$4
    [[ "$scale" == 1000 || "$scale" == 10000 || "$scale" == 100000 ]]
    [[ "$round" =~ ^[1-5]$ && "$name" == "repository-$scale-$round" ]]
    token="$CANDIDATE:$name:$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
    printf '%s\n' "$token" > "$dir/repository-token.txt"
    evidence_args+=("-Pandroid.testInstrumentationRunnerArguments.m7RepositoryEvidenceToken=$token")
    if ! reset_repository_sandbox > "$dir/reset.log" 2>&1; then
      printf '%s\n' 'Synthetic reset refused or failed' >> "$dir/reset.log"
      printf '1\n' > "$dir/exit-code.txt"
      printf 'NOT_RUN\n' > "$dir/gradle-exit-code.txt"
      failed=1
      return 0
    fi
  fi
  adb logcat -c
  (
    cd android
    "${GRADLE[@]}" :app:connectedDebugAndroidTest --rerun "-Pandroid.testInstrumentationRunnerArguments.class=$classes" "${evidence_args[@]}"
  ) 2>&1 | tee "$dir/gradle.log" || status=$?
  printf '%s\n' "$status" > "$dir/gradle-exit-code.txt"
  adb logcat -d -v raw -s KanataM7:I KanataM604Bench:I '*:S' > "$dir/metrics.log" || status=1
  if [[ -d android/app/build/outputs/androidTest-results/connected ]]; then
    cp -a android/app/build/outputs/androidTest-results/connected "$dir/junit"
  else status=1; fi
  if ! sha256sum --check "$OUT/apk.sha256" > "$dir/apk-check.txt"; then status=1; fi
  if ! sha256sum "$APK" "$TEST_APK" > "$dir/apk.sha256" || ! cmp -s "$OUT/apk.sha256" "$dir/apk.sha256"; then status=1; fi
  printf '%s\n' "$status" > "$dir/exit-code.txt"
  if (( status != 0 )); then failed=1; fi
}
stage=benchmarks
run_test native com.yubin.formyself.KanataM7CapacityTest
for scale in 1000 10000 100000; do
  for round in 1 2 3 4 5; do
    run_test "rotation-$scale-$round" 'com.yubin.formyself.KanataM604WebViewRotationE2ETest#m604_02_100kFullMasterPasswordRotationBenchmark' "$scale"
  done
done
# New SQL-only cases run separately from the untouched Native and rotation entry points.
run_test write-1000 'com.yubin.formyself.KanataM7WriteCapacityTest#m7_writes_1k' 1000
run_test write-10000 'com.yubin.formyself.KanataM7WriteCapacityTest#m7_writes_10k' 10000
run_test write-100000 'com.yubin.formyself.KanataM7WriteCapacityTest#m7_writes_100k' 100000
# R4: independent fresh candidate DB per scale/round. Never reuse R3 SQL results.
for scale in 1000 10000 100000; do
  for round in 1 2 3 4 5; do
    run_test "repository-$scale-$round" 'com.yubin.formyself.KanataM7RepositoryCapacityTest#m7_repository_batch128' "$scale" "$round"
  done
done
stage=aggregation
python3 docs/qa/kanata-sqlite-m7/aggregate.py android "$OUT" || failed=1
if (( failed == 0 )); then stage=complete; fi
exit "$failed"
