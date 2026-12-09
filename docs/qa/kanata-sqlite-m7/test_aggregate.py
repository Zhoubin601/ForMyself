"""Unit fixtures for evidence accounting ONLY; not performance or device evidence."""
import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from aggregate import (aggregate, stats, ANDROID_CASES, WEB_CASES, SCALES,
                       ANDROID_APKS, ROTATION_TEST, ROTATION_ARCHIVE_PAGES, ROTATION_CHECKSUM_SCOPE, decode_rotation_frames)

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
        self.android();self.assertFalse(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],195)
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
        self.assertEqual(status['sampleCount'],187)
        for message in ('cross-round','APK digest mismatch','JUnit identity','nonzero Gradle'):
            self.assertTrue(any(message in error for error in status['errors']),message)
    def test_android_token_and_missing_frame_rejected(self):
        self.android();d=self.out/'rotation-100000-2'
        # Even moving both token and metrics together cannot impersonate another round.
        for name in ('rotation-token.txt','metrics.log'):
            (d/name).write_bytes((self.out/'rotation-100000-1'/name).read_bytes())
        d=self.out/'rotation-100000-3';path=d/'metrics.log';path.write_text('\n'.join(path.read_text().splitlines()[:-1]))
        self.assertTrue(aggregate('android',self.out));status=self.status()
        self.assertEqual(status['sampleCount'],191)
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
        self.assertEqual(self.status()['sampleCount'],189)
        for message in ('bind candidate, scale and round','original full-rotation checks failed','fixture fingerprint or scale/count mismatch'):
            self.assertTrue(any(message in e for e in self.status()['errors']),message)
    def test_android_missing_scale_and_drift(self):
        self.android()
        import shutil
        for r in range(1,6): shutil.rmtree(self.out/f'rotation-1000-{r}')
        self.rewrite_rotation(10000,2,lambda row:row.update(baselineLogicalChecksumHex=SHA,finalLogicalChecksumHex=SHA))
        self.assertTrue(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],185)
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
    def test_web_complete_then_bad_fingerprint_and_memory(self):
        self.web();self.assertFalse(aggregate('web',self.out));self.assertEqual(self.status()['sampleCount'],150)
        path=self.out/'100000'/'round-5'/'web-capacity-100000.json';r=json.loads(path.read_text());r['fixture']['normalizedMessageChainSha256']='b'*64;r['metrics']['diskPage50']['memory']['peakResidentMiB']=769;self.dump(path,r)
        self.assertTrue(aggregate('web',self.out));self.assertTrue(any('fixture drift' in e for e in self.status()['errors']));self.assertTrue(any('over-limit' in e for e in self.status()['errors']))

if __name__=='__main__': unittest.main()
