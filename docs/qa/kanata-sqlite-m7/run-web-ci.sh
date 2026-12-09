#!/usr/bin/env bash
set -euo pipefail
BASELINE=d3eba68af5ed184dcc3a082394af28b2a84f57d3
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]] || { echo 'M7 Web requires GitHub-hosted synthetic CI'; exit 1; }
CANDIDATE=$(git rev-parse HEAD)
git merge-base --is-ancestor "$BASELINE" "$CANDIDATE"
[[ "$CANDIDATE" == "${GITHUB_SHA:?}" ]]
OUT="${RUNNER_TEMP:?}/m7-web"
mkdir "$OUT"
TAG=p7-m7-synthetic-ci
FROZEN=".kanata-web-dist.local/$TAG"
[[ ! -e "$FROZEN" && -f dist/index.html ]]
mkdir -p "$FROZEN"
cp -a dist/. "$FROZEN/"
python3 - "$FROZEN" "$OUT" "$BASELINE" "$CANDIDATE" <<'PY'
import hashlib,json,sys
from pathlib import Path
from datetime import datetime,timezone
frozen,out=map(Path,sys.argv[1:3])
resources=[{'path':p.relative_to(frozen).as_posix(),'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in sorted(frozen.rglob('*')) if p.is_file()]
assert resources and not (frozen/'qa-build.json').exists()
marker={'m7':True,'syntheticOnly':True,'productionPreview':True,'sourceHead':sys.argv[4],'baseline':sys.argv[3], 'resourceCount':len(resources),'resourceDigest':hashlib.sha256(json.dumps(resources,sort_keys=True).encode()).hexdigest(),'lockSha256':hashlib.sha256(Path('package-lock.json').read_bytes()).hexdigest(),'frozenAt':datetime.now(timezone.utc).isoformat()}
(frozen/'qa-build.json').write_text(json.dumps(marker,indent=2)+'\n')
(out/'candidate.json').write_text(json.dumps({'marker':marker,'resources':resources},indent=2)+'\n')
PY
{
  git status --short; uname -a; lscpu; free -m; df -T .; node --version
  node --input-type=module -e "import {chromium} from 'playwright-core'; import {execFileSync} from 'node:child_process'; console.log(execFileSync(chromium.executablePath(),['--version'],{encoding:'utf8'}))"
} > "$OUT/environment.txt" 2>&1
# Dedicated loopback-only preview. Strict port prevents attaching to an unrelated server.
node node_modules/vite/bin/vite.js preview --host 127.0.0.1 --port 4175 --strictPort --outDir "$FROZEN" > "$OUT/preview.log" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true; wait "$server" 2>/dev/null || true' EXIT
ready=0
for i in $(seq 1 60); do
  kill -0 "$server"
  if curl --noproxy '*' -fsS http://127.0.0.1:4175/qa-build.json | cmp -s - "$FROZEN/qa-build.json"; then ready=1; break; fi
  sleep 1
done
(( ready == 1 ))
failed=0
for count in 1000 10000 100000; do
  for round in 1 2 3 4 5; do
    dir="$OUT/$count/round-$round"; mkdir -p "$dir"
    status=0
    KANATA_M7_WEB_OUTPUT="$dir" node docs/qa/kanata-continuous/p7/verify-capacity-web.mjs "$count" "$TAG" 4175 > "$dir/driver.log" 2>&1 || status=$?
    printf '%s\n' "$status" > "$dir/exit-code.txt"
    if (( status != 0 )); then failed=1; fi
    if [[ ! -f "$dir/web-capacity-$count.json" ]]; then failed=1; fi
  done
done
python3 docs/qa/kanata-sqlite-m7/aggregate.py web "$OUT" || failed=1
exit "$failed"
