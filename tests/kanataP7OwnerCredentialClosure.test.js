import test from 'node:test'
import assert from 'node:assert/strict'
import { createAndroidKanataSqliteDriver } from '../src/platform/storage/androidKanataSqliteDriver.js'

const exact = { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
const binding = { purpose: 'rotation-prepare', ownerId: 'native-owner', sessionRevision: 7, authoritativeEpoch: 3,
  generationId: 'active-gen', sequence: 4, recordDigest: 'ab'.repeat(32) }
const salt = 'AAAAAAAAAAAAAAAAAAAAAA=='
const valid = '42'.repeat(32)
const request = { protocol: 'kanata-p7-active-credential-v1', nonce: 'synthetic-client-nonce', binding }
const challengeId = 'synthetic-proof-challenge'

function harness({ identity = exact, inject = true, initialize = async () => {}, capture } = {}) {
  const calls = []
  let count = 0
  let current = true
  const captureCurrentCredentialBinding = capture ?? (async input => {
    calls.push(['capture', input])
    return { ...binding, lease: 'native-extra' }
  })
  const driver = createAndroidKanataSqliteDriver({
    initialize,
    bridge: {
      async prepare() { return { token: 'open-token', salt } },
      async unlock() { return { lease: 'lease-' + (++count) } },
      async completeOpen() {},
      async close() {},
    },
    resolveP7Identity: async () => identity,
    ...(inject ? { p7CredentialTransport: {
      captureCurrentCredentialBinding,
      async beginCurrentCredentialProof(input) { calls.push(['begin', input]); return { ...input, challengeId, salt } },
      async verifyCurrentCredentialProof(input) {
        calls.push(['verify', input])
        if (input.kek !== valid) throw Error('synthetic incorrect KEK')
        return { ...input, verified: true }
      },
      async cancelCurrentCredentialProof(input) { calls.push(['cancel', input]) },
    } } : {}),
  })
  const open = () => driver.open({
    sessionRevision: 7, ownerGeneration: count + 1, deriveKey: async () => new Uint8Array(32),
    assertCurrent() { if (!current) throw Error('owner changed') },
  }, { create: false })
  return { driver, open, calls, revoke() { current = false } }
}

async function start(proof) {
  const nativeBinding = await proof.captureCurrentCredentialBinding('rotation-prepare')
  assert.equal(nativeBinding.lease, undefined)
  const offer = await proof.beginCurrentCredentialProof({
    ...request, binding: nativeBinding, lease: 'caller-forged', password: 'caller-extra',
  })
  assert.equal(offer.lease, undefined)
  return { ...request, binding: nativeBinding, challengeId: offer.challengeId }
}

test('driver is off by default; ordinary, M2 and near-match IDs never touch the injected proof transport', async () => {
  const disabled = harness({ inject: false })
  assert.equal((await disabled.open()).p7CredentialProof, undefined)
  for (const packageId of ['com.yubin.formyself', 'com.yubin.formyself.m2qa', 'com.yubin.formyself.p7qa.evil']) {
    const h = harness({ identity: { ...exact, packageId } })
    const { p7CredentialProof } = await h.open()
    await assert.rejects(p7CredentialProof.captureCurrentCredentialBinding('rotation-prepare'), /REFUSED/)
    assert.equal(h.calls.length, 0)
  }
})

test('ready per-owner closure strips raw password and lease/KEK from results', async () => {
  const h = harness({ initialize: async op => assert.rejects(
    op.p7CredentialProof.captureCurrentCredentialBinding('rotation-prepare'), /REFUSED/,
  ) })
  const { p7CredentialProof } = await h.open()
  assert.equal(h.calls.length, 0)
  assert.equal(JSON.stringify(p7CredentialProof), '{}')
  const ticket = await start(p7CredentialProof)
  const result = await p7CredentialProof.verifyCurrentCredentialProof({
    ...ticket, kek: valid, password: 'extra', lease: 'caller-forged',
  })
  assert.equal(result.verified, true)
  assert.equal(result.lease, undefined)
  assert.equal(result.kek, undefined)
  for (const [, input] of h.calls) {
    assert.equal(input.lease, 'lease-1')
    assert.equal(input.password, undefined)
  }
})

test('consumes wrong credentials, filters nonce/purpose and rejects old ticket on reopen', async () => {
  const h = harness()
  const old = (await h.open()).p7CredentialProof
  await assert.rejects(old.captureCurrentCredentialBinding('rotation-recovery'), /REFUSED/)
  const ticket = await start(old)
  await assert.rejects(old.beginCurrentCredentialProof({ ...request, nonce: 'bad' }), /REFUSED/)
  await assert.rejects(old.verifyCurrentCredentialProof({ ...ticket, kek: '11'.repeat(32) }), /REFUSED/)
  await assert.rejects(old.verifyCurrentCredentialProof({ ...ticket, kek: valid }), /REFUSED/)
  await old.cancelCurrentCredentialProof(ticket)
  await h.driver.release()
  const next = (await h.open()).p7CredentialProof
  await assert.rejects(next.verifyCurrentCredentialProof({ ...ticket, kek: valid }), /REFUSED/)
  await assert.rejects(old.captureCurrentCredentialBinding('rotation-prepare'), /LEASE_REVOKED/)
  await start(next)
  assert.deepEqual(h.calls.map(([name, input]) => [name, input.lease]), [
    ['capture', 'lease-1'], ['begin', 'lease-1'], ['verify', 'lease-1'], ['cancel', 'lease-1'],
    ['capture', 'lease-2'], ['begin', 'lease-2'],
  ])
})

test('a delayed native result cannot survive an owner change or timeout', async t => {
  for (const changed of [true, false]) {
    if (!changed) t.mock.timers.enable({ apis: ['setTimeout'] })
    let finish
    let notify
    const entered = new Promise(resolve => { notify = resolve })
    const h = harness({ capture: () => { notify(); return new Promise(resolve => { finish = resolve }) } })
    const proof = (await h.open()).p7CredentialProof
    const pending = proof.captureCurrentCredentialBinding('rotation-prepare')
    await entered
    if (changed) { h.revoke(); finish(binding) }
    else t.mock.timers.tick(3000)
    await assert.rejects(pending, changed ? /owner changed/ : /REFUSED/)
    if (!changed) finish(binding)
    await assert.rejects(proof.beginCurrentCredentialProof(request), /REFUSED/)
  }
})
