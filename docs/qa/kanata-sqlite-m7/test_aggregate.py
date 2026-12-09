"""Unit fixtures for evidence accounting ONLY; not performance or device evidence."""
import hashlib
import json
import tempfile
import unittest
from pathlib import Path
from aggregate import (aggregate, stats, ANDROID_CASES, WEB_CASES, SCALES,
                       ANDROID_APKS, ROTATION_TEST, decode_rotation_frames)

SHA='a'*64
CANDIDATE='b'*40


def token_for(r): return f'{CANDIDATE}:rotation-{r}:{r:032x}'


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
        for r in range(1,6):
            d=self.out/f'rotation-{r}';self.junit(d,1);self.android_receipts(d)
            classname,name=ROTATION_TEST
            (d/'junit'/'TEST-unit.xml').write_text(f'<testsuite><testcase classname="{classname}" name="{name}"/></testsuite>')
            (d/'rotation-token.txt').write_text(token_for(r)+'\n')
            metrics=dict(totalMs=r,wallWithPostVerifyMs=r+1,androidPeakRssKiB=100,webRendererPeakEffectiveKiB=100)
            summary=dict(scaleMessages=100000,status='PASS',datasetIdentityUnchanged=True,logicalChecksumUnchanged=True,
                dekFingerprintUnchanged=True,dbShaUnchanged=True,baselineLogicalChecksumHex=SHA,cold=metrics,warm=metrics,
                syntheticTransportFixture='合成📦'*1400)
            raw=json.dumps(summary,ensure_ascii=False).encode('utf-8')
            (d/'metrics.log').write_text('\n'.join(encode_frames(raw,token_for(r)))+'\n')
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
        self.android();self.assertFalse(aggregate('android',self.out));self.assertEqual(self.status()['sampleCount'],175)
        path=self.out/'native'/'metrics.log';text=path.read_text();row=next(x for x in text.splitlines() if x.startswith('SAMPLE='))
        path.write_text(text+'\n'+row+'\n');self.assertTrue(aggregate('android',self.out));self.assertTrue(any('duplicate' in e for e in self.status()['errors']))
    def test_android_skipped_rotation_and_truncated(self):
        self.android();d=self.out/'rotation-2';(d/'junit'/'TEST-unit.xml').write_text('<testsuite><testcase><skipped/></testcase></testsuite>')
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
        d=self.out/'rotation-2';(d/'metrics.log').write_bytes((self.out/'rotation-1'/'metrics.log').read_bytes())
        d=self.out/'rotation-3';(d/'apk.sha256').write_text(''.join(f'{"c"*64}  {apk}\n' for apk in ANDROID_APKS))
        d=self.out/'rotation-4';(d/'junit'/'TEST-unit.xml').write_text('<testsuite><testcase classname="Other" name="other"/></testsuite>')
        d=self.out/'rotation-5';(d/'gradle-exit-code.txt').write_text('1\n')
        self.assertTrue(aggregate('android',self.out));status=self.status()
        self.assertEqual(status['sampleCount'],167)
        for message in ('cross-round','APK digest mismatch','JUnit identity','nonzero Gradle'):
            self.assertTrue(any(message in error for error in status['errors']),message)
    def test_android_token_and_missing_frame_rejected(self):
        self.android();d=self.out/'rotation-2'
        # Even moving both token and metrics together cannot impersonate another round.
        for name in ('rotation-token.txt','metrics.log'):
            (d/name).write_bytes((self.out/'rotation-1'/name).read_bytes())
        d=self.out/'rotation-3';path=d/'metrics.log';path.write_text('\n'.join(path.read_text().splitlines()[:-1]))
        self.assertTrue(aggregate('android',self.out));status=self.status()
        self.assertEqual(status['sampleCount'],171)
        self.assertTrue(any('bind candidate and round' in e for e in status['errors']))
        self.assertTrue(any('missing rotation frames' in e for e in status['errors']))
    def test_web_complete_then_bad_fingerprint_and_memory(self):
        self.web();self.assertFalse(aggregate('web',self.out));self.assertEqual(self.status()['sampleCount'],150)
        path=self.out/'100000'/'round-5'/'web-capacity-100000.json';r=json.loads(path.read_text());r['fixture']['normalizedMessageChainSha256']='b'*64;r['metrics']['diskPage50']['memory']['peakResidentMiB']=769;self.dump(path,r)
        self.assertTrue(aggregate('web',self.out));self.assertTrue(any('fixture drift' in e for e in self.status()['errors']));self.assertTrue(any('over-limit' in e for e in self.status()['errors']))

if __name__=='__main__': unittest.main()
