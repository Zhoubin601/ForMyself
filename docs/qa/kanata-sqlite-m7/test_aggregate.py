"""Unit fixtures for evidence accounting ONLY; not performance or device evidence."""
import json
import tempfile
import unittest
from pathlib import Path
from aggregate import aggregate, stats, ANDROID_CASES, WEB_CASES, SCALES

SHA='a'*64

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
    def android(self):
        native=self.out/'native';self.junit(native,3)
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
            d=self.out/f'rotation-{r}';self.junit(d,1)
            metrics=dict(totalMs=r,wallWithPostVerifyMs=r+1,androidPeakRssKiB=100,webRendererPeakEffectiveKiB=100)
            summary=dict(scaleMessages=100000,status='PASS',datasetIdentityUnchanged=True,logicalChecksumUnchanged=True,
                dekFingerprintUnchanged=True,dbShaUnchanged=True,baselineLogicalChecksumHex=SHA,cold=metrics,warm=metrics)
            (d/'metrics.log').write_text('M604_100K_FULL_ROTATION_BENCH='+json.dumps(summary))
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
    def test_web_complete_then_bad_fingerprint_and_memory(self):
        self.web();self.assertFalse(aggregate('web',self.out));self.assertEqual(self.status()['sampleCount'],150)
        path=self.out/'100000'/'round-5'/'web-capacity-100000.json';r=json.loads(path.read_text());r['fixture']['normalizedMessageChainSha256']='b'*64;r['metrics']['diskPage50']['memory']['peakResidentMiB']=769;self.dump(path,r)
        self.assertTrue(aggregate('web',self.out));self.assertTrue(any('fixture drift' in e for e in self.status()['errors']));self.assertTrue(any('over-limit' in e for e in self.status()['errors']))

if __name__=='__main__': unittest.main()
