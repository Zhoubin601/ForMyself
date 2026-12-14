import assert from 'node:assert/strict'
import { createServer } from 'node:http'
import { test } from 'node:test'
import { readDevtoolsJson, singleLocalPageTarget, summarizeTransport } from './p7-ui-transport-observation.mjs'

const local = item => item === 'https://localhost/'
const target = { id: 'target-fixture', url: 'https://localhost/', type: 'page' }
const baseline = {
  serial: 'emulator-5554', pid: '199', port: '1234',
  state: 'device', pidNow: '199', sockets: 'fake 00000 @webview_devtools_remote_199',
  forwards: 'emulator-5554\t tcp:1234 localabstract:webview_devtools_remote_199\n',
  targets: [target], initialTarget: target.id, version: true, events: ['browser-disconnected'],
}

test('single target selection fails closed on ambiguous or invalid observations', () => {
  assert.equal(singleLocalPageTarget([target], local), target.id)
  assert.equal(singleLocalPageTarget([target, target], local), null)
  assert.equal(singleLocalPageTarget([{ ...target, id: undefined }], local), null)
  assert.equal(singleLocalPageTarget([{ ...target, url: 'https://foreign.invalid' }], local), null)
})

test('living target is distinguished from disconnected browser without IDs, URLs or raw replies', () => {
  const observed = summarizeTransport({ ...baseline, events: [...baseline.events, 'not-allowed'] })
  assert.deepEqual(observed, {
    adbConnected: true, hostPidStillCurrent: true, hostSocketStillListed: true, forwardStillListed: true,
    cdpVersionResponded: true, cdpTargetListResponded: true, originalSingleTargetStillListed: true,
    events: ['browser-disconnected'],
  })
  assert.doesNotMatch(JSON.stringify(observed), /target-fixture|emulator-5554|1234|localhost|not-allowed/)
})

test('missing evidence is not reported as PID or target death', () => {
  const observed = summarizeTransport({ ...baseline, pidNow: null, sockets: null, forwards: null, targets: null })
  assert.equal(observed.hostPidStillCurrent, null)
  assert.equal(observed.hostSocketStillListed, null)
  assert.equal(observed.forwardStillListed, null)
  assert.equal(observed.cdpTargetListResponded, false)
  assert.equal(observed.originalSingleTargetStillListed, null)
  const gone = summarizeTransport({ ...baseline, pidNow: '', targets: [] })
  assert.equal(gone.hostPidStillCurrent, false)
  assert.equal(gone.originalSingleTargetStillListed, false)
})

test('localhost diagnostic parses bounded JSON and never follows redirects', async () => {
  const server = createServer((request, response) => {
    if (request.url === '/json/version') response.end(JSON.stringify({ Browser: 'mock' }))
    else return response.writeHead(302, { Location: '/json/version' }).end()
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  try {
    const port = String(server.address().port)
    assert.deepEqual(await readDevtoolsJson(port, 'version'), { Browser: 'mock' })
    assert.equal(await readDevtoolsJson(port, 'list'), null)
    assert.equal(await readDevtoolsJson(port, '..'), null)
  } finally {
    server.closeAllConnections()
    await new Promise(resolve => server.close(resolve))
  }
})
