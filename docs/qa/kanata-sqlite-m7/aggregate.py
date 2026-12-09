#!/usr/bin/env python3
"""Validate M7 round evidence, retaining failures. No historical evidence or cross-platform pooling."""
import json
import math
import statistics
import sys
from collections import defaultdict
from pathlib import Path
import xml.etree.ElementTree as ET

SCALES = (1000, 10000, 100000)
ROUNDS = set(range(1, 6))
ANDROID_CASES = {
    **{(name, phase): 5 for name in ('recent50', 'older50', 'locate50')
       for phase in ('connection-reopen', 'warm-connection')},
    **{(name, 'warm-connection'): 5 for name in ('scopeCountAndIsolation', 'memorySourceRevisionSql', 'singleInsertSqlCommit')},
    **{(name, 'fresh-output'): 5 for name in ('schemeCExport', 'stagingRestoreAndVerifiedApply')},
}
WEB_CASES = {
    'portableImportActualCoordinator': 'fresh-profile',
    'coldPageReloadAndProtectedLoad': 'browser-process-restart',
    'recent50Warm': 'warm-browser', 'diskPage50': 'warm-browser',
    'indexedExactSearch': 'warm-browser', 'saveHeader': 'warm-browser',
    'fullExportActualCoordinator': 'warm-browser', 'fullRestoreActualCoordinator': 'warm-browser',
    'restoredMessageProofExportVerification': 'warm-browser',
    'masterPasswordActualUiTransaction': 'warm-browser',
}


def finite(value):
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value) and value >= 0


def sha256(value):
    return isinstance(value, str) and len(value) == 64 and all(c in '0123456789abcdef' for c in value)


def stats(values):
    values = sorted(v for v in values if finite(v))
    return None if not values else {'n': len(values), 'p50': statistics.median(values),
                                    'p95': values[math.ceil(len(values) * .95) - 1],
                                    'min': values[0], 'max': values[-1]}


def aggregate(platform, out):
    errors, samples, fixtures, plans, packages = [], [], [], [], []
    def fail(message):
        errors.append(message)
    def read(path):
        try:
            return json.loads(path.read_text())
        except (OSError, ValueError) as exc:
            fail(f'{path.relative_to(out)}: {exc}')
            return None
    def logs(path, prefix):
        try:
            lines = path.read_text().splitlines()
        except OSError as exc:
            fail(str(exc)); return []
        rows = []
        for line in lines:
            if line.startswith(prefix):
                try:
                    row = json.loads(line[len(prefix):])
                    if not isinstance(row, dict): raise ValueError('expected object')
                    rows.append(row)
                except ValueError as exc:
                    fail(f'{path.relative_to(out)}: invalid/truncated {prefix}: {exc}')
        return rows
    def exit_ok(directory):
        try:
            if (directory / 'exit-code.txt').read_text().strip() != '0': fail(f'{directory.name}: nonzero test exit')
        except OSError as exc: fail(str(exc))
    def junit_ok(directory, expected):
        files = list((directory / 'junit').rglob('TEST-*.xml'))
        cases = []
        for path in files:
            try:
                root = ET.parse(path).getroot()
                cases.extend(root.iter('testcase'))
            except (OSError, ET.ParseError) as exc: fail(str(exc))
        if len(cases) != expected or any(c.find('failure') is not None or c.find('error') is not None or c.find('skipped') is not None for c in cases):
            fail(f'{directory.name}: JUnit expected {expected} executed PASS, got {len(cases)} cases')
    if platform == 'android':
        directory = out / 'native'; exit_ok(directory); junit_ok(directory, 3)
        path = directory / 'metrics.log'
        samples = logs(path, 'SAMPLE='); fixtures = logs(path, 'FIXTURE='); plans = logs(path, 'PLAN='); packages = logs(path, 'PACKAGE=')
        for s in samples:
            s['platform'] = 'android-native-sqlcipher'
            if s.get('verified') is not True or not sha256(s.get('fixtureFingerprint')): fail('unverified native sample')
            for k in ('totalMs', 'cpuMs', 'rssHwmKiB', 'sampledRssPeakKiB', 'dbBytes', 'walBytes', 'dbPeakBytes', 'walPeakBytes'):
                if not finite(s.get(k)): fail(f'native missing {k}')
            if not finite(s.get('rssHwmKiB')) or not 0 < s['rssHwmKiB'] <= 512 * 1024: fail('Android native RSS gate failed')
        for scale in SCALES:
            f = [x for x in fixtures if x.get('scale') == scale]
            if len(f) != 1 or not all(sha256(f[0].get(k)) for k in ('physicalSha256', 'projectedSha256')):
                fail(f'{scale}: missing fixture proof'); continue
            group = [s for s in samples if s.get('scale') == scale]
            if any(s.get('fixtureFingerprint') != f[0]['physicalSha256'] for s in group): fail(f'{scale}: fixture drift')
            if len(group) != sum(ANDROID_CASES.values()): fail(f'{scale}: unexpected native sample count')
            for (name, phase), count in ANDROID_CASES.items():
                found = [s for s in group if s.get('scenario') == name and s.get('phase') == phase]
                if len(found) != count or {s.get('round') for s in found} != ROUNDS: fail(f'{scale}/{name}/{phase}: missing or duplicate rounds')
            found = [x for x in packages if x.get('scale') == scale]
            if len(found) != 5 or {x.get('round') for x in found} != ROUNDS or any(not finite(x.get('bytes')) or x['bytes'] <= 0 for x in found): fail(f'{scale}: missing package sizes')
        for scenario in ('recent50', 'older50', 'locate50', 'locateAnchor'):
            found = [x for x in plans if x.get('scenario') == scenario]
            if len(found) != 3 or {x.get('scale') for x in found} != set(SCALES) or any('SEARCH' not in x.get('detail', '') or 'INDEX' not in x.get('detail', '') for x in found): fail(f'{scenario}: missing index plans')
        for round in sorted(ROUNDS):
            directory = out / f'rotation-{round}'; exit_ok(directory); junit_ok(directory, 1)
            found = logs(directory / 'metrics.log', 'M604_100K_FULL_ROTATION_BENCH=')
            if len(found) != 1: fail(f'rotation-{round}: expected one complete full-rotation summary'); continue
            summary = found[0]
            fixtures.append({'scenario':'fullRotation', 'round':round, **{k:v for k,v in summary.items() if k not in ('cold','warm')}})
            if summary.get('scaleMessages') != 100000 or summary.get('status') != 'PASS' or any(summary.get(k) is not True for k in ('datasetIdentityUnchanged','logicalChecksumUnchanged','dekFingerprintUnchanged','dbShaUnchanged')):
                fail(f'rotation-{round}: original full-rotation checks failed')
            for phase in ('cold','warm'):
                m = summary.get(phase, {})
                sample = {**m,'platform':'android-native-plus-webview','scale':100000,'round':round,'scenario':'fullMasterPasswordRotation','phase':'m6-first-rotation' if phase=='cold' else 'm6-subsequent-rotation',
                          'fixtureFingerprint':summary.get('baselineLogicalChecksumHex'),'cpuMs':None,'dbBytes':None,'walBytes':None}
                samples.append(sample)
                if not finite(m.get('totalMs')) or m['totalMs'] > 120000: fail(f'rotation-{round}/{phase}: 120s gate failed')
                if not finite(m.get('wallWithPostVerifyMs')): fail(f'rotation-{round}/{phase}: missing readback-inclusive wall time')
                if not finite(m.get('androidPeakRssKiB')) or not 0 < m['androidPeakRssKiB'] <= 512*1024: fail(f'rotation-{round}/{phase}: Android app RSS gate failed')
                # M6 reports aggregate renderer HWM, not per-PID lifetime HWM. Sum <=512 MiB is sufficient but
                # sum >512 MiB is inconclusive for the per-process Android gate; retain original data and block evidence.
                rss=m.get('webRendererPeakEffectiveKiB')
                if not finite(rss) or not 0 < rss <= 512*1024: fail(f'rotation-{round}/{phase}: insufficient evidence for Android renderer per-process 512 MiB ceiling')
    elif platform == 'web':
        candidate=read(out/'candidate.json') or {}; marker=candidate.get('marker')
        for scale in SCALES:
            fingerprints=set()
            for round in sorted(ROUNDS):
                directory=out/str(scale)/f'round-{round}'; exit_ok(directory)
                result=read(directory/f'web-capacity-{scale}.json')
                if result is None: continue
                if result.get('count')!=scale or result.get('kind')!='production-chrome-actual-coordinator' or result.get('forcedGC') is not False or result.get('build')!=marker:
                    fail(f'{scale}/{round}: invalid candidate or browser evidence')
                fixture=result.get('fixture',{}); fixtures.append({'scale':scale,'round':round,**fixture})
                pair=(fixture.get('normalizedMessageChainSha256'),fixture.get('normalizedMemoryChainSha256'))
                if all(sha256(v) for v in pair) and fixture.get('messages')==scale: fingerprints.add(pair)
                else: fail(f'{scale}/{round}: missing normalized fixture fingerprint')
                if result.get('status')!='PASS': fail(f'{scale}/{round}: browser driver status {result.get("status")}')
                for name,phase in WEB_CASES.items():
                    m=result.get('metrics',{}).get(name)
                    if not isinstance(m,dict): fail(f'{scale}/{round}: missing {name}'); continue
                    after=m.get('memory',{}); before=m.get('memoryBefore',{})
                    # CPU delta is valid only for matched epoch/PID. New/vanished PIDs are explicit gaps.
                    b={(p['epoch'],p['pid']):p['cpuSeconds'] for p in before.get('rendererProcesses',[])}
                    a={(p['epoch'],p['pid']):p['cpuSeconds'] for p in after.get('rendererProcesses',[])}
                    matched=set(a)&set(b); complete=set(a)==set(b) and bool(matched)
                    delta=sum(a[k]-b[k] for k in matched)*1000 if matched else None
                    sample={'platform':'web-linux-chromium','scale':scale,'round':round,'scenario':name,'phase':phase,
                            'fixtureFingerprint':pair[0],'totalMs':m.get('ms'),'protectedLoadMs':m.get('value',{}).get('protectedLoadMs') if name=='coldPageReloadAndProtectedLoad' else None,'cpuMatchedMs':delta,'cpuComplete':complete,
                            'rssPeakMiB':after.get('peakResidentMiB'),'dbBytes':None,'walBytes':None,'raw':m}
                    samples.append(sample)
                    if not finite(m.get('ms')) or not finite(after.get('peakResidentMiB')) or after['peakResidentMiB']>768 or after['peakResidentMiB']<=0:
                        fail(f'{scale}/{round}/{name}: missing or over-limit Web metrics')
                    if after.get('unobservedRendererExits'): fail(f'{scale}/{round}/{name}: renderer lifetime gap')
                    if name in ('portableImportActualCoordinator','saveHeader') and m.get('value',{}).get('saved') is not True:
                        fail(f'{scale}/{round}/{name}: pending save or save error')
                    if name=='coldPageReloadAndProtectedLoad' and not finite(m.get('value',{}).get('protectedLoadMs')):
                        fail(f'{scale}/{round}: missing protected load measurement')
            if len(fingerprints)!=1: fail(f'{scale}: fixture drift or no complete fixture')
    else:
        raise ValueError('unknown platform')
    groups=defaultdict(list)
    for row in samples: groups[(row.get('platform'),row.get('scale'),row.get('scenario'),row.get('phase'))].append(row)
    summaries=[]
    fields=('totalMs','protectedLoadMs','cpuMs','cpuMatchedMs','rssHwmKiB','sampledRssPeakKiB','rssPeakMiB','dbBytes','walBytes','dbPeakBytes','walPeakBytes','androidPeakRssKiB','webRendererPeakEffectiveKiB','wallWithPostVerifyMs')
    for key, rows in groups.items():
        summaries.append(dict(zip(('platform','scale','scenario','phase'),key),rounds=[r.get('round') for r in rows],sampleCount=len(rows),completeCpuRoundCount=sum(r.get('cpuComplete') is True for r in rows) if key[0]=='web-linux-chromium' else None,metrics={f:stats([r.get(f) for r in rows]) for f in fields}))
    with (out/'raw-samples.jsonl').open('w') as handle:
        for row in samples: handle.write(json.dumps(row,ensure_ascii=False)+'\n')
    report={'status':'INCREMENT_EVIDENCE_COMPLETE' if not errors else 'INCREMENT_EVIDENCE_INCOMPLETE_OR_FAILED', 'platform':platform,
            'notM7Acceptance':True,'sampleCount':len(samples),'p95Method':'nearest rank ceil(0.95*n); P50 median; n=5 P95=max',
            'errors':errors,'fixtures':fixtures,'plans':plans,'packages':packages,'summaries':summaries,
            'remainingCoverage':(['true cold boot, JS repository timings, complete write mix, 1k/10k full rotation, rotation CPU/db/WAL, per-PID lifetime renderer evidence'] if platform=='android' else ['complete write mix, world/ID isolation, full CPU across renderer replacement, continuous renderer discovery, exact frozen target comparison'])}
    (out/'summary.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps({'status':report['status'],'sampleCount':len(samples),'errors':errors},ensure_ascii=False))
    return bool(errors)


if __name__=='__main__':
    if len(sys.argv)!=3: sys.exit('usage: aggregate.py android|web ARTIFACT_DIR')
    sys.exit(aggregate(sys.argv[1],Path(sys.argv[2])))
