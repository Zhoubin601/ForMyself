import test from 'node:test'
import assert from 'node:assert/strict'
import { classifyP7ExitInfo } from './p7-ui-exit-info.mjs'

const row = (time, pid = '42', process = 'com.yubin.formyself.p7qa', reason = 5) =>
  `ApplicationExitInfo #0:
    timestamp=2026-12-14 12:00:${time} pid=${pid} realUid=10007 packageUid=10007
    process=${process} reason=${reason} (label) subreason=21 (FORCE STOP) status=9
    description=private-string trace=private-path`
const classify = (dump, stop = '2026-12-14 12:00:10.000 +0800', elapsed = 10000) =>
  classifyP7ExitInfo(dump, '42', '2026-12-14 12:00:00.000 +0800', stop, elapsed)

test('reports only an allowlisted enum, not record data or inferred force stop', () => {
  for (const [code, label] of [[1,'EXIT_SELF'],[2,'SIGNALED'],[3,'LOW_MEMORY'],[5,'CRASH_NATIVE'],[10,'USER_REQUESTED'],[99,'UNKNOWN']]) {
    assert.equal(classify(row('05.000', '42', 'com.yubin.formyself.p7qa', code)), label)
  }
})
test('denies wrong pid, foreign process, historical/after-cutoff or ambiguous record', () => {
  for (const input of [row('05.000','43'), row('05.000','42','com.yubin.formyself.p7qa:worker'),
    row('11.000'), row('05.000')+'\n'+row('06.000'),row('05.000').replace('12:00:', '11:59:')]) {
    assert.equal(classify(input), 'UNKNOWN')
  }
})
test('rejects inconsistent clock, offset, and noncanonical timestamp', () => {
  assert.equal(classify(row('05.000'), '2026-12-14 12:00:10.000 +0000'), 'UNKNOWN')
  assert.equal(classify(row('05.000'), '2026-12-14 12:00:10.000 +0800', 20000), 'UNKNOWN')
  assert.equal(classify(row('05.000'), '2026-12-14 11:59:59.000 +0800'), 'UNKNOWN')
  assert.equal(classify(row('05.000'), '2026-12-14 12:00:10.%3N +0800'), 'UNKNOWN')
})
