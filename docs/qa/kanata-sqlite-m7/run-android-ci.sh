#!/usr/bin/env bash
set -euo pipefail

# Only a fresh, hosted QA emulator is authorized. Gradle connected tests may uninstall their APK.
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]] || { echo 'M7 requires GitHub-hosted synthetic CI'; exit 1; }
BASELINE=d3eba68af5ed184dcc3a082394af28b2a84f57d3
R2_BASELINE=c7193247024744627fa29f436c5324d42b1f076e
R3_BASELINE=09a1fcca98445a34a59d985c1ca8cc14b41a9034
CANDIDATE=$(git rev-parse HEAD)
git merge-base --is-ancestor "$BASELINE" "$CANDIDATE"
git merge-base --is-ancestor "$R2_BASELINE" "$CANDIDATE"
git merge-base --is-ancestor "$R3_BASELINE" "$CANDIDATE"
[[ "$CANDIDATE" == "${GITHUB_SHA:?}" ]]
OUT="${RUNNER_TEMP:?}/m7-android"
mkdir "$OUT"
ASSET=docs/qa/kanata-sqlite-m6/portable/m7-message-queries.json
WRITE_ASSET=docs/qa/kanata-sqlite-m6/portable/m7-write-queries.json
[[ ! -e "$ASSET" && ! -e "$WRITE_ASSET" ]]
trap 'rm -f -- "$ASSET" "$WRITE_ASSET"' EXIT

mapfile -t devices < <(adb devices | awk '$2=="device" {print $1}')
[[ ${#devices[@]} == 1 && "${devices[0]}" == emulator-* ]]
export ANDROID_SERIAL="${devices[0]}"
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 34 ]]
if adb shell pm list packages | tr -d '\r' | grep -Eq '^package:com\.yubin\.formyself($|\.)'; then
  echo 'M7 requires an empty synthetic emulator; refusing existing app installation'; exit 1
fi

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
{
  printf 'baseline=%s\nr2Baseline=%s\nr3Baseline=%s\ncandidate=%s\n' "$BASELINE" "$R2_BASELINE" "$R3_BASELINE" "$CANDIDATE"
  git rev-parse 'HEAD^{tree}'
  git status --short
  sha256sum package-lock.json "$ASSET" "$WRITE_ASSET" \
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
python3 docs/qa/kanata-sqlite-m7/aggregate.py android "$OUT" || failed=1
exit "$failed"
