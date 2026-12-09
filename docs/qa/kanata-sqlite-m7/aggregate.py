#!/usr/bin/env python3
"""Validate M7 round evidence, retaining failures. No historical evidence or cross-platform pooling."""
import hashlib
import json
import re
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
WRITE_CASES = {'batch128SqlCommit': (128, 1), 'groupLinked3SqlCommit': (3, 1),
               'isolatedEditDeleteAuditSqlCommit': (1, 2)}
WRITE_PHASE = 'warm-connection-full-sync'
WRITE_TESTS = {1000: 'm7_writes_1k', 10000: 'm7_writes_10k', 100000: 'm7_writes_100k'}
WRITE_CLASS = 'com.yubin.formyself.KanataM7WriteCapacityTest'
REPOSITORY_TEST = ('com.yubin.formyself.KanataM7RepositoryCapacityTest', 'm7_repository_batch128')
REPOSITORY_CASE = 'batch128RepositoryCommit'
REPOSITORY_PHASE = 'warm-candidate-method-commit'
EVENT_CASE = 'ordinaryMoveEventRepositoryCommit'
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


# Android-only M7 transport. No fallback to the truncated M6 legacy marker.
ROTATION_PREFIX = 'M7_ROTATION_V1='
ROTATION_LEGACY = 'M604_100K_FULL_ROTATION_BENCH='
ROTATION_CHUNK_BYTES = 1024
ROTATION_MAX_BYTES = 1024 * 1024
ROTATION_TOKEN = r'[0-9a-f]{40}:rotation-(?:1000|10000|100000)-[1-5]:[0-9a-f]{32}'
ROTATION_ARCHIVE_PAGES = {1000: 6, 10000: 20, 100000: 200}
ROTATION_CHECKSUM_SCOPE = 'schema-005-full:45-business+5-derived+data_migrations(51-tables;excluding-schema-journal-timestamps)'
ROTATION_FRAME = re.compile(ROTATION_PREFIX + r'(' + ROTATION_TOKEN + r')\|([0-9]{1,4})\|([0-9]{1,4})\|([0-9]{1,7})\|([0-9a-f]{64})\|([0-9a-f]{2,2048})')
ANDROID_APKS = ('android/app/build/outputs/apk/debug/app-debug.apk',
                'android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')
ROTATION_TEST = ('com.yubin.formyself.KanataM604WebViewRotationE2ETest',
                 'm604_02_100kFullMasterPasswordRotationBenchmark')


def decode_rotation_frames(lines, expected_token):
    """Accept exactly one ordered, length- and digest-verified UTF-8 JSON object."""
    if not re.fullmatch(ROTATION_TOKEN, expected_token):
        raise ValueError('invalid rotation token')
    chunks = []
    metadata = None
    for line in lines:
        if line.startswith(ROTATION_LEGACY):
            raise ValueError('legacy/unframed rotation summary is not M7 evidence (possibly truncated)')
        if not line.startswith('M7_ROTATION_V1'):
            continue
        match = ROTATION_FRAME.fullmatch(line)
        if match is None:
            raise ValueError('invalid/truncated rotation frame')
        token, index, count, length, digest, payload = match.groups()
        index, count, length = int(index), int(count), int(length)
        if token != expected_token:
            raise ValueError('foreign rotation token (cross-round evidence)')
        if not 0 < length <= ROTATION_MAX_BYTES or count != (length + ROTATION_CHUNK_BYTES - 1) // ROTATION_CHUNK_BYTES:
            raise ValueError('invalid rotation frame length/count')
        current = (count, length, digest)
        if metadata is None:
            metadata = current
        if metadata != current:
            raise ValueError('inconsistent rotation frame metadata')
        if index != len(chunks) or index >= count:
            raise ValueError('missing, duplicate or out-of-order rotation frame')
        expected_bytes = min(ROTATION_CHUNK_BYTES, length - index * ROTATION_CHUNK_BYTES)
        if len(payload) != expected_bytes * 2:
            raise ValueError('invalid/truncated rotation frame payload length')
        chunks.append(bytes.fromhex(payload))
    if metadata is None or len(chunks) != metadata[0]:
        raise ValueError('missing rotation frames')
    raw = b''.join(chunks)
    if len(raw) != metadata[1] or hashlib.sha256(raw).hexdigest() != metadata[2]:
        raise ValueError('rotation summary length/SHA-256 mismatch')

    def unique_object(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError('duplicate rotation JSON key')
            result[key] = value
        return result

    def invalid_constant(_):
        raise ValueError('invalid rotation JSON constant')

    try:
        row = json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object, parse_constant=invalid_constant)
    except (UnicodeError, ValueError) as exc:
        raise ValueError('invalid rotation JSON: ' + str(exc)) from exc
    if not isinstance(row, dict) or any(not isinstance(row.get(phase), dict) for phase in ('cold', 'warm')):
        raise ValueError('invalid rotation summary object/cold/warm')
    return row


def read_write_rows(path, marker='WRITE_SAMPLE'):
    """Short log records: reject malformed, truncated or ambiguous JSON, including extra bad records."""
    kind = {'WRITE_SAMPLE':'write','REPOSITORY_SAMPLE':'repository','EVENT_SAMPLE':'event'}[marker]
    def unique(pairs):
        value = {}
        for key, item in pairs:
            if key in value: raise ValueError(f'duplicate {kind} JSON key')
            value[key] = item
        return value
    def invalid(_):
        raise ValueError(f'non-finite {kind} JSON constant')
    rows = []
    for line in path.read_text(encoding='utf-8').splitlines():
        if not line.startswith(marker): continue
        if not line.startswith(marker+'=') or len(line.encode('utf-8')) >= 3000:
            raise ValueError(f'invalid/truncated {marker} framing')
        try:
            row = json.loads(line[len(marker)+1:], object_pairs_hook=unique, parse_constant=invalid)
        except ValueError as exc:
            raise ValueError(f'invalid/truncated {marker}: ' + str(exc)) from exc
        if not isinstance(row, dict): raise ValueError(f'invalid {marker} object')
        rows.append(row)
    return rows


def read_apk_manifest(path):
    lines = path.read_text(encoding='ascii').splitlines()
    if len(lines) != len(ANDROID_APKS):
        raise ValueError('expected exactly two APK digests')
    values = {}
    for line, apk in zip(lines, ANDROID_APKS):
        digest, sep, name = line.partition('  ')
        if not sep or name != apk or not sha256(digest):
            raise ValueError('invalid APK digest manifest')
        values[name] = digest
    return values


def append_event_samples(out, samples, repo_manifest, fail):
    """R5 records are separate, and can only accompany an accepted R4 run.

    The R4 validator already establishes candidate/token/APK/bundle/fixture and
    the single JUnit receipt for the actual instrumentation containing both.
    Event identity and all measurements must be present independently.
    """
    paired = {(row['scale'], row['round']):row for row in samples
              if row.get('platform') == 'android-repository-native-bridge'
              and row.get('scenario') == REPOSITORY_CASE}
    event_recipes = {}
    try:
        if repo_manifest is None: raise ValueError('repository manifest missing')
        event_recipes = repo_manifest['fixtures']
        fingerprints = set()
        for scale in SCALES:
            recipe = event_recipes[str(scale)]
            digest = recipe.get('eventFingerprint')
            ids = [recipe.get(k) for k in ('eventWorldId','eventInstanceId','alternateWorldId','alternateInstanceId')]
            if (not sha256(digest) or digest in fingerprints
                or any(not isinstance(v,str) or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._:-]{0,199}',v) for v in ids)
                or len(set(ids)) != 4 or recipe.get('eventLocation') != f'M7 R5 synthetic location {scale}'):
                raise ValueError('event recipe fingerprint or scope mismatch')
            fingerprints.add(digest)
    except (KeyError, TypeError, ValueError) as exc:
        fail(f'Android event manifest: {exc}'); event_recipes = {}
    seen_ids = set()
    accepted = 0
    for scale in SCALES:
        for r in sorted(ROUNDS):
            directory = out / f'repository-{scale}-{r}'
            try:
                rows = read_write_rows(directory/'metrics.log', 'EVENT_SAMPLE')
                if len(rows) != 1: raise ValueError('expected exactly one event sample')
                row = rows[0]
                batch = paired.get((scale,r))
                if batch is None: raise ValueError('event has no verified paired Repository/JUnit/APK run')
                recipe = event_recipes.get(str(scale))
                if recipe is None: raise ValueError('event manifest missing')
                common = ('runToken','scale','round','bundleSha256','appApkSha256','testApkSha256',
                          'fixtureFingerprint','batchFingerprint','worlds','conversations','fixtureMessages','pid')
                if (any(row.get(k) != batch[k] or type(row.get(k)) is not type(batch[k]) for k in common)
                    or row.get('scenario') != EVENT_CASE or row.get('phase') != REPOSITORY_PHASE
                    or any(row.get(k) != recipe[k] for k in ('eventFingerprint','eventWorldId','eventInstanceId',
                                                            'alternateWorldId','alternateInstanceId'))
                    or row.get('eventKind') != 'move'):
                    raise ValueError('event candidate, fixture, APK, paired process or round mismatch')
                event_id = row.get('eventId')
                ids = (event_id,row.get('effectId'),row.get('auditId'))
                if (any(not isinstance(v,str) or not re.fullmatch(r'[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}',v) for v in ids)
                    or len(set(ids)) != 3 or any(v in seen_ids for v in ids)
                    or row.get('acknowledgedEventId') != event_id or row.get('readbackEventId') != event_id):
                    raise ValueError('event acknowledgement/readback identity missing or reused')
                expected = {'historyCount':scale+128,'beforeRevision':1,'afterRevision':2,'commits':1,
                            'bridgeBegins':1,'effectCount':1,'auditCount':1,'auditSnapshotsVerified':2,'effectRuleVersion':1}
                if (any(type(row.get(k)) is not int or row[k] != value for k,value in expected.items())
                    or any(type(row.get(k)) is not int or row[k] <= 0 for k in ('bridgeQueries','bridgeExecutes','beforeActorRevision'))
                    or type(row.get('afterActorRevision')) is not int or row['afterActorRevision'] != row['beforeActorRevision']+1
                    or row.get('beforeStatus') != 'candidate' or row.get('afterStatus') != 'committed'
                    or row.get('effectPath') != 'state.location' or row.get('effectOperation') != 'set'
                    or not isinstance(row.get('beforeLocation'),str) or row['beforeLocation'] == recipe['eventLocation']
                    or row.get('effectLocation') != recipe['eventLocation'] or row.get('afterLocation') != recipe['eventLocation']
                    or any(row.get(k) is not True for k in ('verified','reopenVerified','otherWorldVerified'))):
                    raise ValueError('event native commit or effect/audit/isolated reopened readback proof missing')
                fields = ('totalMs','readbackMs','appObservationMs','cpuMs','pid','rssBeforeKiB','rssAfterKiB','rssHwmKiB',
                          'sampledRssPeakKiB','verificationHwmKiB','samplerObservations','dbBytesBefore','walBytesBefore',
                          'dbBytes','walBytes','dbPeakBytes','walPeakBytes','javaHeapBytes','nativeHeapBytes')
                if (not all(finite(row.get(k)) for k in fields)
                    or any(row[k] <= 0 for k in ('totalMs','readbackMs','appObservationMs','pid','rssBeforeKiB','rssAfterKiB',
                                                'rssHwmKiB','sampledRssPeakKiB','verificationHwmKiB','dbBytesBefore','dbBytes'))
                    or row['appObservationMs'] < row['totalMs'] or type(row['samplerObservations']) is not int or row['samplerObservations'] < 2
                    or row['dbPeakBytes'] < row['dbBytes'] or row['walPeakBytes'] < row['walBytes']
                    or max(row['rssHwmKiB'],row['verificationHwmKiB'],row['sampledRssPeakKiB']) > 512*1024
                    or row.get('cpuScope') != 'instrumented-app-process-eval-window-including-polling-sampler'
                    or not all(k in row for k in ('gcCountBefore','gcCountAfter','webViewCpuMs','webViewRssKiB'))
                    or row['webViewCpuMs'] is not None or row['webViewRssKiB'] is not None
                    or row.get('rendererMissingReason') != 'RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE'):
                    raise ValueError('event missing/inconsistent metrics, RSS gate or attribution boundary')
                seen_ids.update(ids)
                samples.append({**row,'platform':'android-event-repository-native-bridge'})
                accepted += 1
            except (OSError, ValueError, TypeError) as exc:
                fail(f'{directory.name}: {exc}')
    if accepted != 15: fail(f'Android expected 15 verified ordinary event samples, got {accepted}')
    if len(samples) != 270: fail(f'Android expected 270 raw samples, got {len(samples)}')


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
    def junit_ok(directory, expected, identity=None):
        files = list((directory / 'junit').rglob('TEST-*.xml'))
        cases = []
        valid = True
        for path in files:
            try:
                root = ET.parse(path).getroot()
                cases.extend(root.iter('testcase'))
            except (OSError, ET.ParseError) as exc:
                fail(str(exc)); valid = False
        if len(cases) != expected or any(c.find('failure') is not None or c.find('error') is not None or c.find('skipped') is not None for c in cases):
            fail(f'{directory.name}: JUnit expected {expected} executed PASS, got {len(cases)} cases'); valid = False
        if identity is not None and [(c.get('classname'), c.get('name')) for c in cases] != [identity]:
            kind = 'rotation' if identity == ROTATION_TEST else 'repository' if identity == REPOSITORY_TEST else 'write'
            fail(f'{directory.name}: unexpected {kind} JUnit identity'); valid = False
        return valid
    def android_run_ok(directory, expected_apks):
        try:
            if (directory / 'gradle-exit-code.txt').read_text().strip() != '0' or (directory / 'exit-code.txt').read_text().strip() != '0':
                raise ValueError('nonzero Gradle or test exit')
            if expected_apks is None or read_apk_manifest(directory/'apk.sha256') != expected_apks:
                raise ValueError('APK digest mismatch')
            if (directory/'apk-check.txt').read_text().splitlines() != [f'{apk}: OK' for apk in ANDROID_APKS]:
                raise ValueError('APK check did not confirm both files')
            return True
        except (OSError, ValueError) as exc:
            fail(f'{directory.name}: {exc}'); return False
    if platform == 'android':
        try:
            expected_apks = read_apk_manifest(out/'apk.sha256')
        except (OSError, ValueError) as exc:
            fail(f'Android APK manifest: {exc}'); expected_apks = None
        try:
            candidate_lines = [line.removeprefix('candidate=') for line in (out/'environment.txt').read_text().splitlines() if line.startswith('candidate=')]
            if len(candidate_lines) != 1 or not re.fullmatch(r'[0-9a-f]{40}', candidate_lines[0]):
                raise ValueError('invalid candidate identity')
            candidate = candidate_lines[0]
        except (OSError, ValueError) as exc:
            fail(f'Android candidate: {exc}'); candidate = None
        directory = out / 'native'; exit_ok(directory); junit_ok(directory, 3)
        android_run_ok(directory, expected_apks)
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
        rotation_fingerprints = set()
        for scale in SCALES:
            fingerprints = set()
            for round in sorted(ROUNDS):
                directory = out / f'rotation-{scale}-{round}'
                run_ok = android_run_ok(directory, expected_apks)
                junit_pass = junit_ok(directory, 1, ROTATION_TEST)
                try:
                    token = (directory/'rotation-token.txt').read_text(encoding='ascii').strip()
                    if candidate is None or not token.startswith(f'{candidate}:rotation-{scale}-{round}:'):
                        raise ValueError('rotation token does not bind candidate, scale and round')
                    summary = decode_rotation_frames((directory/'metrics.log').read_text(encoding='utf-8').splitlines(), token)
                except (OSError, ValueError) as exc:
                    fail(f'rotation-{scale}-{round}: {exc}'); continue
                if not (run_ok and junit_pass): continue
                fixtures.append({'scenario':'fullRotation', 'round':round, **{k:v for k,v in summary.items() if k not in ('cold','warm')}})
                if summary.get('scaleMessages') != scale or summary.get('status') != 'PASS' or any(summary.get(k) is not True for k in ('datasetIdentityUnchanged','logicalChecksumUnchanged','dekFingerprintUnchanged','dbShaUnchanged')):
                    fail(f'rotation-{scale}-{round}: original full-rotation checks failed'); continue
                pages = ROTATION_ARCHIVE_PAGES[scale]
                fingerprint = summary.get('baselineLogicalChecksumHex')
                if (not sha256(fingerprint) or summary.get('finalLogicalChecksumHex') != fingerprint
                    or summary.get('nativeMessageCountBefore') != scale or summary.get('nativeMessageCountAfter') != scale
                    or summary.get('nativeLogicalChecksumScope') != ROTATION_CHECKSUM_SCOPE
                    or summary.get('nativeCoveredTableCount') != 51
                    or summary.get('nativeWorldCount') != 1
                    or summary.get('nativeGenerator') != 'KanataM6SyntheticDataset.populateUniformDataset'
                    or summary.get('jsSeedKey') != 'm604-bench-100k' or summary.get('jsPageSize') != 50
                    or summary.get('jsArchivePages') != pages or summary.get('jsActiveMessages') != 50
                    or summary.get('jsMessages') != pages * 50 + 50 or summary.get('vaultRecords') != 20):
                    fail(f'rotation-{scale}-{round}: fixture fingerprint or scale/count mismatch'); continue
                fingerprints.add(fingerprint)
                for phase in ('cold','warm'):
                    m = summary.get(phase, {})
                    sample = {**m,'platform':'android-native-plus-webview','scale':scale,'round':round,'scenario':'fullMasterPasswordRotation','phase':'m6-first-rotation' if phase=='cold' else 'm6-subsequent-rotation',
                              'fixtureFingerprint':fingerprint}
                    samples.append(sample)
                    if m.get('label') != phase: fail(f'rotation-{scale}-{round}/{phase}: rotation phase label mismatch')
                    if (m.get('cpuScope') != 'instrumented-app-process-wall-with-readback'
                        or not finite(m.get('cpuMs')) or m['cpuMs'] <= 0 or not finite(m.get('cpuPid')) or m['cpuPid'] <= 0
                        or m.get('cpuMissingReason') is not None):
                        fail(f'rotation-{scale}-{round}/{phase}: app CPU missing or unattributed ({m.get("cpuMissingReason")})')
                    if ('webViewCpuMs' not in m or m['webViewCpuMs'] is not None
                        or m.get('webViewCpuMissingReason') != 'RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE'):
                        fail(f'rotation-{scale}-{round}/{phase}: renderer CPU attribution boundary missing')
                    if (m.get('sizeScope') != 'immediate-generation-db-and-wal-sampled-sum'
                        or not all(finite(m.get(k)) for k in ('dbBytes','walBytes','dbPeakBytes','walPeakBytes','dbFileCount','dbSizeSamples','dbSizeMissingSamples'))
                        or m['dbBytes'] <= 0 or m['dbFileCount'] <= 0 or m['dbSizeSamples'] <= 0
                        or m['dbPeakBytes'] < m['dbBytes'] or m['walPeakBytes'] < m['walBytes']
                        or (m['dbSizeMissingSamples'] > 0) != bool(m.get('dbSizeMissingReason'))):
                        fail(f'rotation-{scale}-{round}/{phase}: database/WAL size evidence missing or inconsistent ({m.get("dbSizeMissingReason")})')
                    if not finite(m.get('totalMs')) or m['totalMs'] > 120000: fail(f'rotation-{scale}-{round}/{phase}: 120s gate failed')
                    if not finite(m.get('wallWithPostVerifyMs')): fail(f'rotation-{scale}-{round}/{phase}: missing readback-inclusive wall time')
                    if not finite(m.get('androidPeakRssKiB')) or not 0 < m['androidPeakRssKiB'] <= 512*1024: fail(f'rotation-{scale}-{round}/{phase}: Android app RSS gate failed')
                    # M6 reports aggregate renderer HWM, not per-PID lifetime HWM. Sum <=512 MiB is sufficient but
                    # sum >512 MiB is inconclusive for the per-process Android gate; retain original data and block evidence.
                    rss=m.get('webRendererPeakEffectiveKiB')
                    if not finite(rss) or not 0 < rss <= 512*1024: fail(f'rotation-{scale}-{round}/{phase}: insufficient evidence for Android renderer per-process 512 MiB ceiling')
            if len(fingerprints) != 1: fail(f'rotation-{scale}: fixture drift or no complete fingerprint')
            elif fingerprints & rotation_fingerprints: fail(f'rotation-{scale}: fingerprint reused across scales')
            rotation_fingerprints.update(fingerprints)
        if len(samples) != 195: fail(f'Android expected 195 existing raw samples, got {len(samples)}')
        # New SQL-only observations must match the old native fixture fingerprint for each scale.
        # Never accept a failing/missing JUnit or foreign candidate's rows into the new series.
        try:
            query_hash = hashlib.sha256((out/'write-query-catalog.json').read_bytes()).hexdigest()
        except OSError as exc:
            fail(f'Android write query catalog: {exc}'); query_hash = None
        for scale in SCALES:
            directory = out / f'write-{scale}'
            run_ok = android_run_ok(directory, expected_apks)
            junit_pass = junit_ok(directory, 1, (WRITE_CLASS, WRITE_TESTS[scale]))
            try:
                token = (directory/'write-token.txt').read_text(encoding='ascii').strip()
                if candidate is None or not re.fullmatch(re.escape(f'{candidate}:write-{scale}:') + r'[0-9a-f]{32}', token):
                    raise ValueError('write token does not bind candidate and scale')
            except (OSError, ValueError) as exc:
                fail(f'write-{scale}: {exc}'); continue
            try:
                rows = read_write_rows(directory/'metrics.log')
            except (OSError, ValueError) as exc:
                fail(f'write-{scale}: {exc}'); continue
            expected = {(name, r) for name in WRITE_CASES for r in ROUNDS}
            valid = []
            seen = set()
            native_fixture = [f for f in fixtures if f.get('scale') == scale and 'physicalSha256' in f]
            fingerprint = native_fixture[0].get('physicalSha256') if len(native_fixture) == 1 else None
            for row in rows:
                name, r = row.get('scenario'), row.get('round')
                if not isinstance(name, str) or type(r) is not int or (name, r) not in expected:
                    fail(f'write-{scale}: unexpected scenario or round'); continue
                if (name, r) in seen:
                    fail(f'write-{scale}/{name}/{r}: duplicate write sample'); continue
                seen.add((name,r))
                n, commits = WRITE_CASES[name]
                if (row.get('runToken') != token or type(row.get('scale')) is not int or row['scale'] != scale
                    or row.get('phase') != WRITE_PHASE or row.get('verified') is not True
                    or not sha256(fingerprint) or row.get('fixtureFingerprint') != fingerprint
                    or query_hash is None or row.get('queryCatalogSha256') != query_hash
                    or type(row.get('rowsWritten')) is not int
                    or row['rowsWritten'] != n or type(row.get('commits')) is not int or row['commits'] != commits
                    or row.get('readback') != 'reopened-bounded-exact-and-final-integrity'
                    or row.get('cpuScope') != 'instrumented-process-including-sampler'):
                    fail(f'write-{scale}/{name}/{r}: identity, fixture or verification mismatch'); continue
                if name == 'isolatedEditDeleteAuditSqlCommit':
                    if ('restoredFingerprint' not in row or row['restoredFingerprint'] is not None
                        or not sha256(row.get('postWriteFingerprint')) or row['postWriteFingerprint'] == fingerprint
                        or row.get('fixtureDisposition') != 'discard-isolated-db-with-immutable-audits'):
                        fail(f'write-{scale}/{name}/{r}: immutable audit disposition or post-write fingerprint mismatch'); continue
                elif (row.get('restoredFingerprint') != fingerprint or 'postWriteFingerprint' not in row
                      or row['postWriteFingerprint'] is not None or row.get('fixtureDisposition') != 'reset-to-baseline'):
                    fail(f'write-{scale}/{name}/{r}: identity, fixture or verification mismatch'); continue
                fields = ('totalMs','cpuMs','pid','rssBeforeKiB','rssAfterKiB','rssHwmKiB','sampledRssPeakKiB',
                          'samplerObservations','dbBytes','walBytes','dbPeakBytes','walPeakBytes','verificationHwmKiB',
                          'javaHeapBytes','nativeHeapBytes')
                if (not all(finite(row.get(k)) for k in fields)
                    or any(row[k] <= 0 for k in ('pid','rssBeforeKiB','rssAfterKiB','rssHwmKiB','sampledRssPeakKiB','dbBytes','verificationHwmKiB'))
                    or row['samplerObservations'] < 2 or row['dbPeakBytes'] < row['dbBytes'] or row['walPeakBytes'] < row['walBytes']
                    or max(row['rssHwmKiB'], row['verificationHwmKiB'], row['sampledRssPeakKiB']) > 512*1024
                    or not all(k in row for k in ('gcCountBefore','gcCountAfter'))):
                    fail(f'write-{scale}/{name}/{r}: missing/inconsistent metrics or Android RSS gate failed'); continue
                valid.append({**row, 'platform':'android-native-sqlcipher-write-sql-only'})
            if len(rows) != len(expected) or seen != expected or len(valid) != len(expected):
                fail(f'write-{scale}: expected {len(expected)} unique verified SQL samples, got {len(valid)}')
            elif run_ok and junit_pass:
                samples.extend(valid)
        if len(samples) != 240: fail(f'Android expected 240 raw samples, got {len(samples)}')
        # R4 uses the actual M2/M4 candidate fixture, not the R3 M6 Native uniform
        # fingerprint. Method latency and app observation/verification windows are distinct.
        repo_manifest = None
        try:
            def unique_manifest(pairs):
                values = {}
                for key, value in pairs:
                    if key in values: raise ValueError('duplicate repository manifest key')
                    values[key] = value
                return values
            def invalid_manifest_constant(_):
                raise ValueError('non-finite repository manifest constant')
            repo_manifest = json.loads((out/'repository-manifest.json').read_text(encoding='utf-8'),
                                       object_pairs_hook=unique_manifest, parse_constant=invalid_manifest_constant)
            if not isinstance(repo_manifest, dict) or candidate is None or repo_manifest.get('candidate') != candidate:
                raise ValueError('repository manifest candidate mismatch')
            bundle_hash = hashlib.sha256((out/'repository-probe.js').read_bytes()).hexdigest()
            if repo_manifest.get('bundleSha256') != bundle_hash:
                raise ValueError('repository bundle digest mismatch')
            recipes = repo_manifest.get('fixtures')
            if not isinstance(recipes, dict) or set(recipes) != {str(s) for s in SCALES}:
                raise ValueError('repository fixture scales mismatch')
            for field in ('fixtureFingerprint','batchFingerprint'):
                if any(not isinstance(f, dict) or not sha256(f.get(field)) for f in recipes.values()) or len({f[field] for f in recipes.values()}) != 3:
                    raise ValueError('repository fixture/batch fingerprint missing or reused')
            for f in recipes.values():
                if (type(f.get('worlds')) is not int or f['worlds'] != 2
                    or type(f.get('conversations')) is not int or f['conversations'] < 3
                    or type(f.get('fixtureMessages')) is not int or f['fixtureMessages'] != 2):
                    raise ValueError('repository fixture counts mismatch')
        except (OSError, ValueError, TypeError) as exc:
            fail(f'Android repository manifest: {exc}'); repo_manifest = None
        repository_count = 0
        for scale in SCALES:
            for r in sorted(ROUNDS):
                directory = out / f'repository-{scale}-{r}'
                run_ok = android_run_ok(directory, expected_apks)
                junit_pass = junit_ok(directory, 1, REPOSITORY_TEST)
                try:
                    token = (directory/'repository-token.txt').read_text(encoding='ascii').strip()
                    if candidate is None or not re.fullmatch(re.escape(f'{candidate}:repository-{scale}-{r}:') + r'[0-9a-f]{32}', token):
                        raise ValueError('repository token does not bind candidate, scale and round')
                    rows = read_write_rows(directory/'metrics.log', 'REPOSITORY_SAMPLE')
                    if len(rows) != 1: raise ValueError('expected exactly one repository sample')
                    row = rows[0]
                    if repo_manifest is None or expected_apks is None: raise ValueError('repository manifest or APK receipts missing')
                    recipe = repo_manifest['fixtures'][str(scale)]
                    if (row.get('runToken') != token or type(row.get('scale')) is not int or row['scale'] != scale
                        or type(row.get('round')) is not int or row['round'] != r
                        or row.get('scenario') != REPOSITORY_CASE or row.get('phase') != REPOSITORY_PHASE
                        or row.get('bundleSha256') != repo_manifest['bundleSha256']
                        or row.get('appApkSha256') != expected_apks[ANDROID_APKS[0]]
                        or row.get('testApkSha256') != expected_apks[ANDROID_APKS[1]]
                        or any(row.get(k) != recipe[k] for k in ('fixtureFingerprint','batchFingerprint','worlds','conversations','fixtureMessages'))):
                        raise ValueError('repository candidate, fixture, APK or round mismatch')
                    expected = {'beforeCount':scale, 'afterCount':scale+128, 'rowsWritten':128, 'commits':1,
                                'bridgeBegins':1, 'bridgeExecutes':128, 'verifiedRows':128, 'readbackPages':3}
                    if (any(type(row.get(k)) is not int or row[k] != value for k,value in expected.items())
                        or type(row.get('bridgeQueries')) is not int or row['bridgeQueries'] < 384
                        or row.get('verified') is not True or row.get('reopenVerified') is not True):
                        raise ValueError('repository native commit or reopened readback proof missing')
                    fields = ('totalMs','readbackMs','appObservationMs','cpuMs','pid','rssBeforeKiB','rssAfterKiB','rssHwmKiB',
                              'sampledRssPeakKiB','verificationHwmKiB','samplerObservations','dbBytesBefore','walBytesBefore',
                              'dbBytes','walBytes','dbPeakBytes','walPeakBytes','javaHeapBytes','nativeHeapBytes')
                    if (not all(finite(row.get(k)) for k in fields)
                        or any(row[k] <= 0 for k in ('totalMs','readbackMs','appObservationMs','pid','rssBeforeKiB','rssAfterKiB',
                                                    'rssHwmKiB','sampledRssPeakKiB','verificationHwmKiB','dbBytesBefore','dbBytes'))
                        or row['appObservationMs'] < row['totalMs'] or row['samplerObservations'] < 2
                        or row['dbPeakBytes'] < row['dbBytes'] or row['walPeakBytes'] < row['walBytes']
                        or max(row['rssHwmKiB'],row['verificationHwmKiB'],row['sampledRssPeakKiB']) > 512*1024
                        or row.get('cpuScope') != 'instrumented-app-process-eval-window-including-polling-sampler'
                        or not all(k in row for k in ('gcCountBefore','gcCountAfter','webViewCpuMs','webViewRssKiB'))
                        or row['webViewCpuMs'] is not None or row['webViewRssKiB'] is not None
                        or row.get('rendererMissingReason') != 'RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE'):
                        raise ValueError('repository missing/inconsistent metrics, RSS gate or attribution boundary')
                    if run_ok and junit_pass:
                        samples.append({**row,'platform':'android-repository-native-bridge'})
                        repository_count += 1
                except (OSError, ValueError, TypeError) as exc:
                    fail(f'{directory.name}: {exc}')
        if repository_count != 15: fail(f'Android expected 15 verified Repository samples, got {repository_count}')
        if len(samples) != 255: fail(f'Android expected 255 raw samples, got {len(samples)}')
        append_event_samples(out, samples, repo_manifest, fail)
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
        summaries.append(dict(zip(('platform','scale','scenario','phase'),key),rounds=[r.get('round') for r in rows],sampleCount=len(rows),completeCpuRoundCount=sum(r.get('cpuComplete') is True for r in rows) if key[0]=='web-linux-chromium' else None,metrics={f:stats([r.get(f) for r in rows]) for f in (fields+('readbackMs','appObservationMs') if key[0] in ('android-repository-native-bridge','android-event-repository-native-bridge') else fields)}))
    with (out/'raw-samples.jsonl').open('w') as handle:
        for row in samples: handle.write(json.dumps(row,ensure_ascii=False)+'\n')
    report={'status':'INCREMENT_EVIDENCE_COMPLETE' if not errors else 'INCREMENT_EVIDENCE_INCOMPLETE_OR_FAILED', 'platform':platform,
            'notM7Acceptance':True,'sampleCount':len(samples),'p95Method':'nearest rank ceil(0.95*n); P50 median; n=5 P95=max',
            'errors':errors,'fixtures':fixtures,'plans':plans,'packages':packages,'summaries':summaries,
            'remainingCoverage':(['true cold boot, Repository write timings beyond batch128 and ordinary move commit, streaming persistence, full group turn orchestration, full batch import, dependent edit/delete propagation, other event transaction types, full WebView CPU/RSS attribution (R4/R5 renderer RSS not measured), unsampled/transient DB/WAL peaks, per-PID lifetime renderer evidence'] if platform=='android' else ['complete write mix, world/ID isolation, full CPU across renderer replacement, continuous renderer discovery, exact frozen target comparison'])}
    (out/'summary.json').write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps({'status':report['status'],'sampleCount':len(samples),'errors':errors},ensure_ascii=False))
    return bool(errors)


if __name__=='__main__':
    if len(sys.argv)!=3: sys.exit('usage: aggregate.py android|web ARTIFACT_DIR')
    sys.exit(aggregate(sys.argv[1],Path(sys.argv[2])))
