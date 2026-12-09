"""Unit fixtures for evidence accounting ONLY; not performance or device evidence."""
import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from aggregate import (aggregate, stats, ANDROID_CASES, WEB_CASES, SCALES,
                       ANDROID_APKS, ROTATION_TEST, ROTATION_ARCHIVE_PAGES, ROTATION_CHECKSUM_SCOPE, decode_rotation_frames,
                       WRITE_CASES, WRITE_CLASS, WRITE_TESTS, WRITE_PHASE,
                       REPOSITORY_TEST, REPOSITORY_CASE, REPOSITORY_PHASE, EVENT_CASE)

SHA='a'*64
CANDIDATE='b'*40


def token_for(r, scale=100000): return f'{CANDIDATE}:rotation-{scale}-{r}:{r:032x}'


def encode_frames(raw, token):
    # Independent fixture encoder: the device producer is Java; these tests exercise Python rejection.
    digest=hashlib.sha256(raw).hexdigest()
    pieces=[raw[i:i+1024] for i in range(0,len(raw),1024)]
    return [f'M7_ROTATION_V1={token}|{i}|{len(pieces)}|{len(raw)}|{digest}|{part.hex()}' for i,part in enumerate(pieces)]

class EvidenceTests(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(prefix='m7-aggregation-unit-')
        self.out=Path(self.tmp.name)
    def tearDown(self): self.tmp.cleanup()
    def dump(self,path,value): path.write_text(json.dumps(value))
    def status(self): return json.loads((self.out/'summary.json').read_text())
    def junit(self,directory,n):
        (directory/'junit').mkdir(parents=True)
        (directory/'exit-code.txt').write_text('0\n')
        (directory/'junit'/'TEST-unit.xml').write_text('<testsuite>'+''.join(f'<testcase name="unit{i}"/>' for i in range(n))+'</testsuite>')
    def android_receipts(self,directory):
        (directory/'gradle-exit-code.txt').write_text('0\n')
        (directory/'apk.sha256').write_bytes((self.out/'apk.sha256').read_bytes())
        (directory/'apk-check.txt').write_text(''.join(f'{apk}: OK\n' for apk in ANDROID_APKS))
    def android(self):
        (self.out/'environment.txt').write_text(f'candidate={CANDIDATE}\n')
        (self.out/'apk.sha256').write_text(''.join(f'{SHA}  {apk}\n' for apk in ANDROID_APKS))
        native=self.out/'native';self.junit(native,3);self.android_receipts(native)
        lines=[]
        def log(prefix,value): lines.append(prefix+'='+json.dumps(value))
        for scale in SCALES:
            log('FIXTURE',dict(scale=scale,physicalSha256=SHA,projectedSha256=SHA))
            for name in ('recent50','older50','locate50','locateAnchor'):
                log('PLAN',dict(scale=scale,scenario=name,detail='SEARCH m USING INDEX messages_scope_time'))
            for r in range(1,6):
                log('PACKAGE',dict(scale=scale,round=r,bytes=1))
                for name,phase in ANDROID_CASES:
                    log('SAMPLE',dict(scale=scale,round=r,scenario=name,phase=phase,fixtureFingerprint=SHA,verified=True,
                        totalMs=r,cpuMs=r,rssHwmKiB=100,sampledRssPeakKiB=50,dbBytes=1,walBytes=0,dbPeakBytes=1,walPeakBytes=1))
        (native/'metrics.log').write_text('\n'.join(lines))
        for scale in SCALES:
            for r in range(1,6):
                d=self.out/f'rotation-{scale}-{r}';self.junit(d,1);self.android_receipts(d)
                classname,name=ROTATION_TEST
                (d/'junit'/'TEST-unit.xml').write_text(f'<testsuite><testcase classname="{classname}" name="{name}"/></testsuite>')
                (d/'rotation-token.txt').write_text(token_for(r, scale)+'\n')
                metrics=dict(totalMs=r,wallWithPostVerifyMs=r+1,androidPeakRssKiB=100,webRendererPeakEffectiveKiB=100,
                             cpuMs=r,cpuPid=123,cpuScope='instrumented-app-process-wall-with-readback',cpuMissingReason=None,
                             webViewCpuMs=None,webViewCpuMissingReason='RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE',
                             sizeScope='immediate-generation-db-and-wal-sampled-sum',dbBytes=4096,walBytes=0,
                             dbPeakBytes=8192,walPeakBytes=4096,dbFileCount=1,dbSizeSamples=5,dbSizeMissingSamples=0,dbSizeMissingReason=None)
                fp=hashlib.sha256(str(scale).encode()).hexdigest()
                pages=ROTATION_ARCHIVE_PAGES[scale]
                summary=dict(scaleMessages=scale,status='PASS',datasetIdentityUnchanged=True,logicalChecksumUnchanged=True,
                    dekFingerprintUnchanged=True,dbShaUnchanged=True,baselineLogicalChecksumHex=fp,finalLogicalChecksumHex=fp,cold={**metrics,'label':'cold'},warm={**metrics,'label':'warm'},
                    nativeMessageCountBefore=scale,nativeMessageCountAfter=scale,nativeLogicalChecksumScope=ROTATION_CHECKSUM_SCOPE,
                    nativeCoveredTableCount=51,nativeWorldCount=1,nativeGenerator='KanataM6SyntheticDataset.populateUniformDataset',
                    jsSeedKey='m604-bench-100k',jsPageSize=50,jsArchivePages=pages,jsActiveMessages=50,jsMessages=pages*50+50,vaultRecords=20,
                    syntheticTransportFixture='合成📦'*1400)
                raw=json.dumps(summary,ensure_ascii=False).encode('utf-8')
                (d/'metrics.log').write_text('\n'.join(encode_frames(raw,token_for(r, scale)))+'\n')
        (self.out/'write-query-catalog.json').write_text('{}')
        query_hash=hashlib.sha256((self.out/'write-query-catalog.json').read_bytes()).hexdigest()
        for scale in SCALES:
            d=self.out/f'write-{scale}';self.junit(d,1);self.android_receipts(d)
            (d/'junit'/'TEST-unit.xml').write_text(f'<testsuite><testcase classname="{WRITE_CLASS}" name="{WRITE_TESTS[scale]}"/></testsuite>')
            token=f'{CANDIDATE}:write-{scale}:{scale:032x}'
            (d/'write-token.txt').write_text(token+'\n')
            rows=[]
            for r in range(1,6):
                for name,(n,commits) in WRITE_CASES.items():
                    rows.append(dict(runToken=token,scale=scale,round=r,scenario=name,phase=WRITE_PHASE,
                        fixtureFingerprint=SHA,restoredFingerprint=None if commits==2 else SHA,
                        postWriteFingerprint='c'*64 if commits==2 else None,
                        fixtureDisposition='discard-isolated-db-with-immutable-audits' if commits==2 else 'reset-to-baseline',
                        queryCatalogSha256=query_hash,verified=True,rowsWritten=n,commits=commits,
                        readback='reopened-bounded-exact-and-final-integrity',cpuScope='instrumented-process-including-sampler',
                        totalMs=r,cpuMs=r,pid=1,rssBeforeKiB=50,rssAfterKiB=55,rssHwmKiB=100,sampledRssPeakKiB=60,
                        samplerObservations=2,dbBytes=4096,walBytes=0,dbPeakBytes=4096,walPeakBytes=4096,verificationHwmKiB=100,
                        javaHeapBytes=500,nativeHeapBytes=500,gcCountBefore='0',gcCountAfter='0'))
            self.write_rows(scale,rows)
        self.repository()
    def repository(self):
        (self.out/'repository-probe.js').write_bytes(b'unit fixture only; no device execution')
        bundle_hash=hashlib.sha256((self.out/'repository-probe.js').read_bytes()).hexdigest()
        recipes={str(scale):dict(fixtureFingerprint=hashlib.sha256(f'fixture-{scale}'.encode()).hexdigest(),
             batchFingerprint=hashlib.sha256(f'batch-{scale}'.encode()).hexdigest(),worlds=2,conversations=3,fixtureMessages=2) for scale in SCALES}
        event_recipes={str(scale):dict(eventFingerprint=hashlib.sha256(f'move-{scale}'.encode()).hexdigest(),
            eventWorldId='world-a',eventInstanceId='actor-a',alternateWorldId='world-b',alternateInstanceId='actor-b',
            eventLocation=f'M7 R5 synthetic location {scale}') for scale in SCALES}
        self.dump(self.out/'repository-manifest.json',dict(candidate=CANDIDATE,bundleSha256=bundle_hash,
            fixtures={k:{**v,**event_recipes[k]} for k,v in recipes.items()}))
        for scale in SCALES:
            for r in range(1,6):
                d=self.out/f'repository-{scale}-{r}';self.junit(d,1);self.android_receipts(d)
                classname,name=REPOSITORY_TEST
                (d/'junit'/'TEST-unit.xml').write_text(f'<testsuite><testcase classname="{classname}" name="{name}"/></testsuite>')
                token=f'{CANDIDATE}:repository-{scale}-{r}:{r:032x}'
                (d/'repository-token.txt').write_text(token+'\n')
                row=dict(runToken=token,scale=scale,round=r,scenario=REPOSITORY_CASE,phase=REPOSITORY_PHASE,
                    bundleSha256=bundle_hash,appApkSha256=SHA,testApkSha256=SHA,**recipes[str(scale)],
                    beforeCount=scale,afterCount=scale+128,rowsWritten=128,commits=1,bridgeBegins=1,bridgeExecutes=128,
                    bridgeQueries=384,verifiedRows=128,readbackPages=3,verified=True,reopenVerified=True,
                    totalMs=r,readbackMs=r+10,appObservationMs=r+20,cpuMs=r,pid=1,rssBeforeKiB=50,rssAfterKiB=55,
                    rssHwmKiB=100,sampledRssPeakKiB=60,verificationHwmKiB=100,samplerObservations=2,
                    dbBytesBefore=4096,walBytesBefore=0,dbBytes=4096,walBytes=0,dbPeakBytes=4096,walPeakBytes=4096,
                    javaHeapBytes=500,nativeHeapBytes=500,gcCountBefore='0',gcCountAfter='0',
                    cpuScope='instrumented-app-process-eval-window-including-polling-sampler',
                    webViewCpuMs=None,webViewRssKiB=None,rendererMissingReason='RENDERER_PID_LIFETIME_NOT_ATTRIBUTABLE')
                # Fabricated only for evidence-accounting tests, never a device measurement.
                event={k:v for k,v in row.items() if k not in ('beforeCount','afterCount','rowsWritten','verifiedRows','readbackPages')}
                event.update({k:v for k,v in event_recipes[str(scale)].items() if k != 'eventLocation'})
                ids=[f'00000000-0000-4000-8000-{scale*100+r*10+i:012x}' for i in range(3)]
                event.update(scenario=EVENT_CASE,eventKind='move',eventId=ids[0],acknowledgedEventId=ids[0],readbackEventId=ids[0],
                    auditId=ids[1],effectId=ids[2],historyCount=scale+128,beforeStatus='candidate',afterStatus='committed',
                    beforeRevision=1,afterRevision=2,beforeActorRevision=3,afterActorRevision=4,
                    effectCount=1,auditCount=1,auditSnapshotsVerified=2,effectPath='state.location',effectOperation='set',
                    effectRuleVersion=1,beforeLocation='synthetic original',effectLocation=event_recipes[str(scale)]['eventLocation'],
                    afterLocation=event_recipes[str(scale)]['eventLocation'],otherWorldVerified=True,bridgeQueries=7,bridgeExecutes=8,
                    totalMs=r/2,readbackMs=r+30,appObservationMs=r+40,cpuMs=r+1)
                (d/'metrics.log').write_text('REPOSITORY_SAMPLE='+json.dumps(row)+'\nEVENT_SAMPLE='+json.dumps(event)+'\n')
    def rewrite_repository(self,scale,round,modify):
        path=self.out/f'repository-{scale}-{round}'/'metrics.log'
        lines=path.read_text().splitlines()
        row=json.loads(lines[0].removeprefix('REPOSITORY_SAMPLE='));modify(row)
        lines[0]='REPOSITORY_SAMPLE='+json.dumps(row)
        path.write_text('\n'.join(lines)+'\n')
    def rewrite_event(self,scale,round,modify):
        path=self.out/f'repository-{scale}-{round}'/'metrics.log'
        lines=path.read_text().splitlines()
        row=json.loads(lines[1].removeprefix('EVENT_SAMPLE='));modify(row)
        lines[1]='EVENT_SAMPLE='+json.dumps(row)
        path.write_text('\n'.join(lines)+'\n')
    def read_write_rows(self,scale):
        return [json.loads(line.removeprefix('WRITE_SAMPLE=')) for line in (self.out/f'write-{scale}'/'metrics.log').read_text().splitlines()]
    def write_rows(self,scale,rows):
        (self.out/f'write-{scale}'/'metrics.log').write_text(''.join('WRITE_SAMPLE='+json.dumps(row)+'\n' for row in rows))
    def web(self):
        marker=dict(m7=True,sourceHead=SHA);self.dump(self.out/'candidate.json',dict(marker=marker))
        for scale in SCALES:
            for r in range(1,6):
                d=self.out/str(scale)/f'round-{r}';d.mkdir(parents=True)
                (d/'exit-code.txt').write_text('0\n')
                before=dict(rendererProcesses=[dict(epoch=1,pid=1,cpuSeconds=1)])
                after=dict(rendererProcesses=[dict(epoch=1,pid=1,cpuSeconds=2)],peakResidentMiB=100)
                metric=dict(ms=r,memory=after,memoryBefore=before,value=dict(saved=True,protectedLoadMs=r))
                self.dump(d/f'web-capacity-{scale}.json',dict(count=scale,kind='production-chrome-actual-coordinator',forcedGC=False,build=marker,
                    fixture=dict(messages=scale,normalizedMessageChainSha256=SHA,normalizedMemoryChainSha256=SHA),status='PASS',metrics={name:metric for name in WEB_CASES}))
    def test_p95(self):
        self.assertEqual(stats([5,1,3,4,2]),dict(n=5,p50=3,p95=5,min=1,max=5))
        self.assertIsNone(stats([None,-1,float('nan')]))
    def test_android_complete_then_duplicate(self):
        self.android();self.assertFalse(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],270)
        path=self.out/'native'/'metrics.log';text=path.read_text();row=next(x for x in text.splitlines() if x.startswith('SAMPLE='))
        path.write_text(text+'\n'+row+'\n');self.assertTrue(aggregate('android',self.out));self.assertTrue(any('duplicate' in e for e in self.status()['errors']))
    def test_android_skipped_rotation_and_truncated(self):
        self.android();d=self.out/'rotation-100000-2';(d/'junit'/'TEST-unit.xml').write_text('<testsuite><testcase><skipped/></testcase></testsuite>')
        (d/'metrics.log').write_text('M604_100K_FULL_ROTATION_BENCH={');self.assertTrue(aggregate('android',self.out));self.assertTrue(any('truncated' in e for e in self.status()['errors']))
    def test_rotation_transport_rejects_damaged_frames(self):
        raw=json.dumps({'cold':{'ms':1},'warm':{'ms':2},'unicode':'合成📦'*1300},ensure_ascii=False).encode()
        frames=encode_frames(raw,token_for(1))
        self.assertEqual(decode_rotation_frames(frames,token_for(1)),json.loads(raw))
        self.assertTrue(all(len(f.encode('ascii'))<2500 for f in frames))
        altered=frames[0][:-2]+('00' if frames[0][-2:]!='00' else 'ff')
        bad_cases={
            'empty':[], 'missing first':frames[1:], 'missing middle':frames[:1]+frames[2:],
            'missing last':frames[:-1], 'duplicate':frames[:1]+frames, 'duplicate entire':frames+frames,
            'out of order':[frames[1],frames[0]]+frames[2:],
            'truncated even hex':[frames[0][:-2]]+frames[1:],
            'truncated odd hex':[frames[0][:-1]]+frames[1:],
            'changed payload same length':[altered]+frames[1:],
            'foreign token':[frames[0].replace(token_for(1),token_for(2))]+frames[1:],
            'different count':[frames[0].replace(f'|0|{len(frames)}|',f'|0|{len(frames)+1}|')]+frames[1:],
            'different digest':[frames[0].replace(hashlib.sha256(raw).hexdigest(),'0'*64)]+frames[1:],
            'legacy mixed':frames+['M604_100K_FULL_ROTATION_BENCH={'],
        }
        for name,bad in bad_cases.items():
            with self.subTest(name=name),self.assertRaises(ValueError): decode_rotation_frames(bad,token_for(1))
    def test_rotation_transport_rejects_valid_hash_invalid_json(self):
        for raw in (b'{',b'[]',b'{"cold":{},"warm":{},"cold":{}}',b'{"cold":{},"warm":{},"x":NaN}',b'{"cold":{},"warm":{},"x":"\xff"}',b'{"cold":[],"warm":{}}'):
            with self.subTest(raw=raw),self.assertRaises(ValueError): decode_rotation_frames(encode_frames(raw,token_for(1)),token_for(1))
    def test_android_cross_round_and_bad_apk_junit_receipts(self):
        self.android()
        d=self.out/'rotation-100000-2';(d/'metrics.log').write_bytes((self.out/'rotation-100000-1'/'metrics.log').read_bytes())
        d=self.out/'rotation-100000-3';(d/'apk.sha256').write_text(''.join(f'{"c"*64}  {apk}\n' for apk in ANDROID_APKS))
        d=self.out/'rotation-100000-4';(d/'junit'/'TEST-unit.xml').write_text('<testsuite><testcase classname="Other" name="other"/></testsuite>')
        d=self.out/'rotation-100000-5';(d/'gradle-exit-code.txt').write_text('1\n')
        self.assertTrue(aggregate('android',self.out));status=self.status()
        self.assertEqual(status['sampleCount'],262)
        for message in ('cross-round','APK digest mismatch','JUnit identity','nonzero Gradle'):
            self.assertTrue(any(message in error for error in status['errors']),message)
    def test_android_token_and_missing_frame_rejected(self):
        self.android();d=self.out/'rotation-100000-2'
        # Even moving both token and metrics together cannot impersonate another round.
        for name in ('rotation-token.txt','metrics.log'):
            (d/name).write_bytes((self.out/'rotation-100000-1'/name).read_bytes())
        d=self.out/'rotation-100000-3';path=d/'metrics.log';path.write_text('\n'.join(path.read_text().splitlines()[:-1]))
        self.assertTrue(aggregate('android',self.out));status=self.status()
        self.assertEqual(status['sampleCount'],266)
        self.assertTrue(any('bind candidate, scale and round' in e for e in status['errors']))
        self.assertTrue(any('missing rotation frames' in e for e in status['errors']))
    def rewrite_rotation(self, scale, round, modify):
        d=self.out/f'rotation-{scale}-{round}'
        token=token_for(round,scale);path=d/'metrics.log'
        row=decode_rotation_frames(path.read_text().splitlines(),token)
        modify(row)
        path.write_text('\n'.join(encode_frames(json.dumps(row).encode(),token))+'\n')
    def test_android_cross_scale_receipts_and_scale_payload(self):
        self.android()
        d=self.out/'rotation-1000-1';other=self.out/'rotation-10000-1'
        for name in ('rotation-token.txt','metrics.log'):
            (d/name).write_bytes((other/name).read_bytes())
        self.rewrite_rotation(10000,2,lambda row:row.update(scaleMessages=100000))
        self.rewrite_rotation(100000,3,lambda row:row.update(jsMessages=350))
        self.assertTrue(aggregate('android',self.out))
        self.assertEqual(self.status()['sampleCount'],264)
        for message in ('bind candidate, scale and round','original full-rotation checks failed','fixture fingerprint or scale/count mismatch'):
            self.assertTrue(any(message in e for e in self.status()['errors']),message)
    def test_android_missing_scale_and_drift(self):
        self.android()
        import shutil
        for r in range(1,6): shutil.rmtree(self.out/f'rotation-1000-{r}')
        self.rewrite_rotation(10000,2,lambda row:row.update(baselineLogicalChecksumHex=SHA,finalLogicalChecksumHex=SHA))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],260)
        self.assertTrue(any('rotation-1000: fixture drift or no complete fingerprint' in e for e in self.status()['errors']))
        self.assertTrue(any('rotation-10000: fixture drift or no complete fingerprint' in e for e in self.status()['errors']))
    def test_android_missing_cpu_or_db_size_is_not_zero(self):
        self.android()
        self.rewrite_rotation(1000,1,lambda row:row['cold'].update(cpuMs=None,cpuMissingReason='PROCESS_CPU_CLOCK_UNAVAILABLE'))
        self.rewrite_rotation(10000,1,lambda row:row['warm'].update(dbBytes=None,walBytes=None,dbSizeMissingSamples=1,dbSizeMissingReason='GENERATION_SIZE_SAMPLE_UNAVAILABLE_OR_CHANGED'))
        self.assertTrue(aggregate('android',self.out))
        for message in ('app CPU missing or unattributed','database/WAL size evidence missing or inconsistent'):
            self.assertTrue(any(message in e for e in self.status()['errors']),message)
        samples=[json.loads(line) for line in (self.out/'raw-samples.jsonl').read_text().splitlines()]
        row=next(s for s in samples if s.get('scale')==1000 and s.get('round')==1 and s.get('phase')=='m6-first-rotation')
        self.assertIsNone(row['cpuMs']);self.assertIsNone(row['webViewCpuMs'])
    def test_android_original_thresholds_and_phase_label(self):
        self.android()
        self.rewrite_rotation(1000,1,lambda row:row['cold'].update(totalMs=120001))
        self.rewrite_rotation(10000,1,lambda row:row['warm'].update(androidPeakRssKiB=512*1024+1))
        self.rewrite_rotation(100000,1,lambda row:row['cold'].update(webRendererPeakEffectiveKiB=512*1024+1,label='warm'))
        self.assertTrue(aggregate('android',self.out))
        for message in ('120s gate failed','Android app RSS gate failed','renderer per-process 512 MiB ceiling','rotation phase label mismatch'):
            self.assertTrue(any(message in e for e in self.status()['errors']),message)
    def test_android_sample_gap_is_reported(self):
        self.android()
        self.rewrite_rotation(1000,1,lambda row:row['cold'].update(dbSizeMissingSamples=1,dbSizeMissingReason='GENERATION_WAL_CHANGED_DURING_SAMPLE'))
        self.assertFalse(aggregate('android',self.out))
        row=next(s for s in map(json.loads,(self.out/'raw-samples.jsonl').read_text().splitlines())
                 if s.get('scale')==1000 and s.get('round')==1 and s.get('phase')=='m6-first-rotation')
        self.assertEqual(row['dbSizeMissingSamples'],1)
        self.assertEqual(row['dbSizeMissingReason'],'GENERATION_WAL_CHANGED_DURING_SAMPLE')
    def test_write_unique_three_scales_and_quantiles(self):
        self.android();self.assertFalse(aggregate('android',self.out));result=self.status()
        self.assertEqual(result['sampleCount'],270)
        groups=[s for s in result['summaries'] if s['platform']=='android-native-sqlcipher-write-sql-only']
        self.assertEqual(len(groups),9)
        self.assertTrue(all(s['sampleCount']==5 and s['metrics']['totalMs']['p50']==3 and s['metrics']['totalMs']['p95']==5 for s in groups))
    def test_write_missing_duplicate_truncated(self):
        self.android();rows=self.read_write_rows(1000);self.write_rows(1000,rows[:-1])
        rows=self.read_write_rows(10000);self.write_rows(10000,rows+[rows[0]])
        path=self.out/'write-100000'/'metrics.log';path.write_text(path.read_text()+'WRITE_SAMPLE={\n')
        self.assertTrue(aggregate('android',self.out));result=self.status()
        for message in ('unique verified SQL samples','duplicate write sample','invalid/truncated WRITE_SAMPLE'):
            self.assertTrue(any(message in e for e in result['errors']),message)
    def test_write_foreign_token_fingerprint_and_scope(self):
        self.android();rows=self.read_write_rows(1000);rows[0]['runToken']=self.read_write_rows(10000)[0]['runToken'];self.write_rows(1000,rows)
        rows=self.read_write_rows(10000);rows[0]['restoredFingerprint']='c'*64;rows[1]['rowsWritten']=999;self.write_rows(10000,rows)
        rows=self.read_write_rows(100000);rows[0]['verified']=False;rows[1]['readback']='count-only';self.write_rows(100000,rows)
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],225)
        self.assertTrue(any('identity, fixture or verification mismatch' in e for e in self.status()['errors']))
    def test_write_catalog_digest_and_duplicate_json_rejected(self):
        self.android();path=self.out/'write-1000'/'metrics.log';lines=path.read_text().splitlines()
        lines[0]=lines[0].replace('"verified": true', '"verified": false, "verified": true');path.write_text('\n'.join(lines))
        (self.out/'write-query-catalog.json').write_text('{"changed":true}')
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],225)
        self.assertTrue(any('duplicate write JSON key' in e for e in self.status()['errors']))
        self.assertTrue(any('identity, fixture or verification mismatch' in e for e in self.status()['errors']))
    def test_write_edit_audit_fingerprint_and_disposition(self):
        self.android();rows=self.read_write_rows(1000)
        edited=next(row for row in rows if row['commits']==2)
        edited['restoredFingerprint']=SHA;edited['fixtureDisposition']='reset-to-baseline'
        self.write_rows(1000,rows);self.assertTrue(aggregate('android',self.out))
        self.assertTrue(any('immutable audit disposition' in e for e in self.status()['errors']))
    def test_write_bad_metrics_or_apk_junit(self):
        self.android();rows=self.read_write_rows(1000);rows[0]['cpuMs']=None;rows[1]['rssHwmKiB']=512*1024+1;rows[2]['walPeakBytes']=-1;self.write_rows(1000,rows)
        d=self.out/'write-10000';(d/'apk.sha256').write_text(''.join(f'{"c"*64}  {apk}\n' for apk in ANDROID_APKS))
        d=self.out/'write-100000';(d/'junit'/'TEST-unit.xml').write_text('<testsuite><testcase><skipped/></testcase></testsuite>')
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],225)
        for message in ('metrics or Android RSS gate failed','APK digest mismatch','JUnit expected'):
            self.assertTrue(any(message in e for e in self.status()['errors']),message)
    def test_repository_independent_groups_and_readback_quantiles(self):
        self.android();self.assertFalse(aggregate('android',self.out));status=self.status()
        self.assertEqual(status['sampleCount'],270)
        groups=[s for s in status['summaries'] if s['platform']=='android-repository-native-bridge']
        self.assertEqual(len(groups),3)
        self.assertTrue(all(s['sampleCount']==5 and s['metrics']['totalMs']['p50']==3 and
            s['metrics']['totalMs']['p95']==5 and s['metrics']['readbackMs']['p95']==15 for s in groups))
        self.assertEqual(len([s for s in status['summaries'] if s['platform']=='android-native-sqlcipher-write-sql-only']),9)
    def test_repository_missing_duplicate_truncated(self):
        self.android()
        (self.out/'repository-1000-1'/'metrics.log').unlink()
        p=self.out/'repository-10000-2'/'metrics.log';p.write_text(p.read_text()*2)
        (self.out/'repository-100000-3'/'metrics.log').write_text('REPOSITORY_SAMPLE={')
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],264)
        self.assertTrue(any('exactly one repository sample' in e for e in self.status()['errors']))
        self.assertTrue(any('invalid/truncated REPOSITORY_SAMPLE' in e for e in self.status()['errors']))
    def test_repository_cross_scale_round_fixture_and_apk(self):
        self.android()
        source=self.out/'repository-10000-1';dest=self.out/'repository-1000-1'
        for name in ('repository-token.txt','metrics.log'): (dest/name).write_bytes((source/name).read_bytes())
        self.rewrite_repository(10000,2,lambda row:row.update(fixtureFingerprint='c'*64))
        self.rewrite_repository(100000,3,lambda row:row.update(testApkSha256='c'*64))
        self.rewrite_repository(100000,4,lambda row:row.update(round=5))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],262)
        self.assertTrue(any('bind candidate, scale and round' in e for e in self.status()['errors']))
        self.assertTrue(any('candidate, fixture, APK or round mismatch' in e for e in self.status()['errors']))
    def test_repository_commit_readback_and_metrics_rejected(self):
        self.android()
        self.rewrite_repository(1000,1,lambda row:row.update(commits=0))
        self.rewrite_repository(1000,2,lambda row:row.update(verifiedRows=127))
        self.rewrite_repository(10000,1,lambda row:row.update(cpuMs=None))
        self.rewrite_repository(10000,2,lambda row:row.update(verificationHwmKiB=512*1024+1))
        self.rewrite_repository(100000,1,lambda row:row.update(webViewCpuMs=0))
        self.rewrite_repository(100000,2,lambda row:row.update(walPeakBytes=-1))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],258)
        self.assertTrue(any('native commit or reopened readback proof missing' in e for e in self.status()['errors']))
        self.assertTrue(any('RSS gate or attribution boundary' in e for e in self.status()['errors']))
    def test_repository_bundle_and_manifest_identity(self):
        self.android();(self.out/'repository-probe.js').write_bytes(b'changed')
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],240)
        self.assertTrue(any('repository bundle digest mismatch' in e for e in self.status()['errors']))
    def test_repository_duplicate_manifest_key(self):
        self.android();p=self.out/'repository-manifest.json'
        p.write_text(p.read_text().replace('"candidate":', '"candidate": "bad", "candidate":',1))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],240)
        self.assertTrue(any('duplicate repository manifest key' in e for e in self.status()['errors']))
    def test_repository_failed_receipts_and_duplicate_json_key(self):
        self.android()
        d=self.out/'repository-1000-1';(d/'junit'/'TEST-unit.xml').write_text('<testsuite><testcase><skipped/></testcase></testsuite>')
        d=self.out/'repository-10000-1';(d/'gradle-exit-code.txt').write_text('1\n')
        d=self.out/'repository-100000-1';p=d/'metrics.log';p.write_text(p.read_text().replace('"verified": true','"verified": true, "verified": true'))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],264)
        for message in ('JUnit expected','nonzero Gradle','duplicate repository JSON key'):
            self.assertTrue(any(message in e for e in self.status()['errors']),message)
    def test_event_independent_quantiles_and_old_counts(self):
        self.android();self.assertFalse(aggregate('android',self.out));status=self.status()
        self.assertEqual(status['sampleCount'],270)
        groups=[s for s in status['summaries'] if s['platform']=='android-event-repository-native-bridge']
        self.assertEqual(len(groups),3)
        self.assertTrue(all(s['sampleCount']==5 and s['metrics']['totalMs']['p50']==1.5 and
            s['metrics']['totalMs']['p95']==2.5 and s['metrics']['readbackMs']['p95']==35 for s in groups))
        raw=[json.loads(line) for line in (self.out/'raw-samples.jsonl').read_text().splitlines()]
        self.assertEqual(sum(r['platform']!='android-event-repository-native-bridge' for r in raw),255)
    def test_event_missing_duplicate_and_truncated(self):
        self.android()
        path=self.out/'repository-1000-1'/'metrics.log';path.write_text(path.read_text().splitlines()[0]+'\n')
        path=self.out/'repository-10000-2'/'metrics.log';path.write_text(path.read_text()+path.read_text().splitlines()[1]+'\n')
        path=self.out/'repository-100000-3'/'metrics.log';path.write_text(path.read_text().splitlines()[0]+'\nEVENT_SAMPLE={\n')
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],267)
        for msg in ('exactly one event sample','invalid/truncated EVENT_SAMPLE'):
            self.assertTrue(any(msg in e for e in self.status()['errors']),msg)
    def test_event_rejects_cross_round_fixture_apk_and_process(self):
        self.android()
        source=self.out/'repository-10000-1'/'metrics.log';dest=self.out/'repository-1000-1'/'metrics.log'
        dest.write_text(dest.read_text().splitlines()[0]+'\n'+source.read_text().splitlines()[1]+'\n')
        self.rewrite_event(10000,2,lambda row:row.update(eventFingerprint='c'*64))
        self.rewrite_event(100000,3,lambda row:row.update(testApkSha256='c'*64))
        self.rewrite_event(100000,4,lambda row:row.update(pid=999))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],266)
        self.assertTrue(any('event candidate, fixture, APK, paired process or round mismatch' in e for e in self.status()['errors']))
    def test_event_rejects_ack_effect_audit_and_isolation(self):
        self.android()
        self.rewrite_event(1000,1,lambda row:row.update(commits=0))
        self.rewrite_event(1000,2,lambda row:row.update(afterRevision=3))
        self.rewrite_event(1000,3,lambda row:row.update(acknowledgedEventId=row['auditId']))
        self.rewrite_event(10000,1,lambda row:row.update(effectLocation='wrong'))
        self.rewrite_event(10000,2,lambda row:row.update(auditSnapshotsVerified=1))
        self.rewrite_event(100000,1,lambda row:row.update(otherWorldVerified=False))
        self.rewrite_event(100000,2,lambda row:row.update(afterActorRevision=row['beforeActorRevision']))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],263)
        self.assertTrue(any('event native commit or effect/audit/isolated reopened readback proof missing' in e for e in self.status()['errors']))
        self.assertTrue(any('event acknowledgement/readback identity' in e for e in self.status()['errors']))
    def test_event_rejects_metrics_gaps_reuse_and_manifest(self):
        self.android()
        self.rewrite_event(1000,1,lambda row:row.update(cpuMs=None))
        self.rewrite_event(1000,2,lambda row:row.update(verificationHwmKiB=512*1024+1))
        self.rewrite_event(1000,3,lambda row:row.update(webViewCpuMs=0))
        self.rewrite_event(1000,4,lambda row:row.update(walPeakBytes=-1))
        path=self.out/'repository-10000-1'/'metrics.log'
        first=json.loads(path.read_text().splitlines()[1].removeprefix('EVENT_SAMPLE='))
        self.rewrite_event(10000,2,lambda row:row.update(eventId=first['eventId'],acknowledgedEventId=first['eventId'],readbackEventId=first['eventId']))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],265)
        self.assertTrue(any('event missing/inconsistent metrics' in e for e in self.status()['errors']))
        self.assertTrue(any('identity missing or reused' in e for e in self.status()['errors']))
        manifest=self.out/'repository-manifest.json';data=json.loads(manifest.read_text());del data['fixtures']['1000']['eventFingerprint'];self.dump(manifest,data)
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],255)
        self.assertTrue(any('Android event manifest' in e for e in self.status()['errors']))
    def test_event_duplicate_key_and_failed_shared_junit(self):
        self.android()
        path=self.out/'repository-1000-1'/'metrics.log';lines=path.read_text().splitlines()
        lines[1]=lines[1].replace('"verified": true','"verified": true, "verified": true');path.write_text('\n'.join(lines)+'\n')
        d=self.out/'repository-10000-1';(d/'junit'/'TEST-unit.xml').write_text('<testsuite><testcase><failure/></testcase></testsuite>')
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],267)
        for msg in ('duplicate event JSON key','no verified paired Repository/JUnit/APK run'):
            self.assertTrue(any(msg in e for e in self.status()['errors']),msg)
    def test_web_complete_then_bad_fingerprint_and_memory(self):
        self.web();self.assertFalse(aggregate('web',self.out));self.assertEqual(self.status()['sampleCount'],150)
        path=self.out/'100000'/'round-5'/'web-capacity-100000.json';r=json.loads(path.read_text());r['fixture']['normalizedMessageChainSha256']='b'*64;r['metrics']['diskPage50']['memory']['peakResidentMiB']=769;self.dump(path,r)
        self.assertTrue(aggregate('web',self.out));self.assertTrue(any('fixture drift' in e for e in self.status()['errors']));self.assertTrue(any('over-limit' in e for e in self.status()['errors']))

if __name__=='__main__': unittest.main()
