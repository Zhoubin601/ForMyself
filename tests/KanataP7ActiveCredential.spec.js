import { describe, expect, it, vi } from 'vitest'
import { P7_ACTIVE_CREDENTIAL_PROTOCOL, verifyP7ActiveCredential } from '../src/application/kanataP7ActiveCredential.js'

const identity = { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
const nonce = 'test_nonce_12345678'
const challengeId = 'challenge_id_123456'
const salt = 'AQIDBAUGBwgJCgsMDQ4PEA=='
const password = 'synthetic-test-password'
function harness() {
  const binding = { purpose: 'rotation-prepare', ownerId: 'owner-1', sessionRevision: 19, authoritativeEpoch: 7,
    generationId: 'gen-aaa', sequence: 10, recordDigest: 'a'.repeat(64) }
  const key = new Uint8Array(32).fill(1)
  const request = { protocol: P7_ACTIVE_CREDENTIAL_PROTOCOL, nonce, binding }
  const offer = { ...request, challengeId, salt }
  const proof = { ...request, challengeId, verified: true }
  const bridge = {
    beginCurrentCredentialProof: vi.fn(async () => offer),
    verifyCurrentCredentialProof: vi.fn(async () => proof),
    cancelCurrentCredentialProof: vi.fn(async () => true),
  }
  const options = { bridge, binding, password, createNonce: () => nonce, assertCurrent: vi.fn(),
    resolveIdentity: vi.fn(async () => identity), deriveKek: vi.fn(async () => key),
  }
  return { options, key, request, offer, proof, bridge }
}
const reason = value => ({ code: 'P7_ACTIVE_CREDENTIAL_REJECTED', reason: value })
describe('P7 read-only active generation credential proof', () => {
  it.each(['backup-export', 'restore-prepare', 'rotation-prepare'])('binds %s with no password or reusable write token', async purpose => {
    const { options, bridge, key, request } = harness()
    options.binding.purpose = purpose
    const result = await verifyP7ActiveCredential(options)
    expect(bridge.beginCurrentCredentialProof).toHaveBeenCalledWith(request)
    expect(bridge.verifyCurrentCredentialProof).toHaveBeenCalledWith({ ...request, challengeId, kek: '01'.repeat(32) })
    expect(JSON.stringify(bridge.verifyCurrentCredentialProof.mock.calls)).not.toContain(password)
    expect(options.deriveKek).toHaveBeenCalledWith(password, salt)
    expect(key).toEqual(new Uint8Array(32))
    expect(result).toEqual({ verified: true, binding: options.binding })
    expect(bridge.cancelCurrentCredentialProof).not.toHaveBeenCalled()
  })
  it('never touches an M2 bridge', async () => {
    const { options, bridge } = harness()
    options.resolveIdentity.mockResolvedValue({ ...identity, packageId: 'com.yubin.formyself.m2qa' })
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_IDENTITY_UNVERIFIED'))
    expect(bridge.beginCurrentCredentialProof).not.toHaveBeenCalled()
  })
  it.each([
    { generationId: 'gen-changed' }, { authoritativeEpoch: 8 }, { sequence: 11 }, { recordDigest: 'b'.repeat(64) },
    { sessionRevision: 20 }, { ownerId: 'owner-2' }, { purpose: 'backup-export' },
  ])('rejects a different binding (%j) before deriving any key', async fields => {
    const { options, offer, bridge } = harness()
    offer.binding = { ...offer.binding, ...fields }
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_CHALLENGE_INVALID'))
    expect(options.deriveKek).not.toHaveBeenCalled()
    expect(bridge.verifyCurrentCredentialProof).not.toHaveBeenCalled()
  })
  it('rejects an epoch drift at final proof and zeroes KEK bytes', async () => {
    const { options, proof, key, bridge } = harness()
    proof.binding = { ...proof.binding, authoritativeEpoch: 99 }
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_PROOF_INVALID'))
    expect(key).toEqual(new Uint8Array(32))
    expect(bridge.cancelCurrentCredentialProof).toHaveBeenCalledOnce()
  })
  it('rejects wrong echoed nonce or ticket', async () => {
    const { options, proof } = harness()
    proof.nonce = 'other_nonce_12345678'
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_PROOF_INVALID'))
    proof.nonce = nonce
    proof.challengeId = 'other_challenge_1234'
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_PROOF_INVALID'))
  })
  it('does not derive for a noncanonical salt and releases the ticket', async () => {
    const { options, offer, bridge } = harness()
    offer.salt = salt.slice(0, 21) + 'B=='
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_CHALLENGE_INVALID'))
    expect(options.deriveKek).not.toHaveBeenCalled()
    expect(bridge.cancelCurrentCredentialProof).toHaveBeenCalledOnce()
  })
  it('does not submit the key after owner expiry during derivation', async () => {
    const { options, bridge, key } = harness()
    let alive = true
    options.assertCurrent.mockImplementation(() => { if (!alive) throw new Error('mock stale owner') })
    options.deriveKek.mockImplementation(async () => { alive = false; return key })
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_OWNER_CHANGED'))
    expect(bridge.verifyCurrentCredentialProof).not.toHaveBeenCalled()
    expect(bridge.cancelCurrentCredentialProof).toHaveBeenCalledOnce()
    expect(key).toEqual(new Uint8Array(32))
  })
  it('never accepts interrupted recovery through the active-proof contract', async () => {
    const { options, bridge } = harness()
    options.binding.purpose = 'rotation-recovery'
    await expect(verifyP7ActiveCredential(options)).rejects.toMatchObject(reason('P7_CREDENTIAL_INPUT_INVALID'))
    expect(bridge.beginCurrentCredentialProof).not.toHaveBeenCalled()
  })
})
