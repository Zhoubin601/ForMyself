import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { test } from 'node:test'
import { verifyArmFirstProbes } from './verify-arm-first-probes.mjs'

const raw = ['ENV_AND_PROVIDERS', 'PERF_AND_CANCEL', 'F08_STD_VECTORS_AND_WIPE',
  'N03_LONG_FIELDS_AND_BOUNDED_MEMORY', 'N03_BRIDGE_AND_WEBVIEW'].map(key => key + '={"fixture":true}').join('\r\n')
const success = 'INSTRUMENTATION_STATUS_CODE: 0\r\n\r\nOK (4 tests)\r\n'

function captured(t, instrumentation, log) {
  const dir = mkdtempSync(join(tmpdir(), 'arm-first-probes-'))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  writeFileSync(join(dir, 'instrumentation.txt'), instrumentation)
  writeFileSync(join(dir, 'probe-log.txt'), log)
  return dir
}

test('checks exact Windows capture bytes without approving or returning data', t => {
  const receipt = verifyArmFirstProbes(captured(t, success, raw))
  assert.equal(receipt.probeCaptureComplete, true)
  assert.equal(receipt.releaseApproval, false)
  assert.equal(receipt.records.length, 5)
  assert.equal(receipt['instrumentation.txt'], createHash('sha256').update(success).digest('hex'))
  assert.equal(receipt['probe-log.txt'], createHash('sha256').update(raw).digest('hex'))
  assert.ok(!JSON.stringify(receipt).includes('fixture'))
})

test('rejects malformed, missing, empty or duplicate probe records', t => {
  for (const log of [
    raw.replace('={"fixture":true}', '=oops'),
    raw.replace('={"fixture":true}', '={}'),
    raw.slice(raw.indexOf('\n') + 1),
    raw + '\r\n' + raw,
  ]) {
    assert.throws(() => verifyArmFirstProbes(captured(t, success, log)),
      /Malformed record|Missing record|Empty or non-object record|Repeated record/u)
  }
})

test('missing, mixed, wrong-count or failed instrumentation never passes', t => {
  for (const instrumentation of ['timed out', success + success, 'OK (3 tests)',
    success + '\r\nINSTRUMENTATION_STATUS_CODE: -2']) {
    assert.throws(() => verifyArmFirstProbes(captured(t, instrumentation, raw)),
      /one successful four-test instrumentation run/u)
  }
})
