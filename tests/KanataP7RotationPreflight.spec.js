import { describe, expect, it, vi } from 'vitest'
import {
  P7_ROTATION_BRIDGE_NAME, P7_ROTATION_NATIVE_METHODS, P7_ROTATION_PROTOCOL, preflightP7Rotation,
} from '../src/application/kanataP7RotationPreflight.js'

const id = {
  status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true,
}
const authMethods = [
  'capturePreGateRotationBinding', 'preparePasswordRotation', 'verifyPasswordRotationTarget', 'commitPasswordRotation',
  'verifyActivePasswordRotationTarget', 'rollbackPasswordRotation', 'cleanupPasswordRotation',
]
const nonce = 'p7-test-nonce-1234'
function setup() {
  const proof = {
    nonce, protocol: P7_ROTATION_PROTOCOL, platform: 'android', packageId: id.packageId,
    sqliteBridgeActivated: true, credentialRecoveryBound: true, activeGenerationId: 'gen-live',
  }
  const state = {
    initialized: true, blocked: false, state: 'FINALIZED', recoveryAction: 'READY',
    activeGenerationId: 'gen-live', cleanupPendingParticipants: [],
  }
  const authStore = Object.fromEntries(authMethods.map(method => [method, vi.fn()]))
  const vaultStore = Object.fromEntries(authMethods.filter(method => method !== 'capturePreGateRotationBinding').map(method => [method, vi.fn()]))
  const nativeBridge = Object.fromEntries(P7_ROTATION_NATIVE_METHODS.map(method => [method, vi.fn()]))
  nativeBridge.probeRotationCapability.mockResolvedValue(proof)
  nativeBridge.probeState.mockResolvedValue(state)
  return {
    options: {
      authStore, vaultStore, nativeBridge, isNativePluginAvailable: vi.fn(() => true), createNonce: () => nonce,
      resolveIdentity: vi.fn(async () => id), assertCurrent: vi.fn(),
    }, proof, state,
  }
}
function reason(code) { return { code: 'P7_SQLITE_ROTATION_UNAVAILABLE', reason: code } }

describe('P7 Android rotation preflight (no production wiring)', () => {
  it('attests one native active generation and supplies Vault only; coordinator adds Auth and native SQLite', async () => {
    const { options } = setup()
    options.vaultStore.preparePasswordRotation.mockImplementation(function () { return this })
    const result = await preflightP7Rotation(options)
    expect(options.isNativePluginAvailable).toHaveBeenCalledWith(P7_ROTATION_BRIDGE_NAME)
    expect(options.nativeBridge.probeRotationCapability).toHaveBeenCalledWith({ nonce })
    expect(result.nativeBridge).toBe(options.nativeBridge)
    expect(result.activeGenerationId).toBe('gen-live')
    expect(result.expectedParticipantIds).toEqual(['auth', 'passwords', 'kanata-sqlite'])
    expect(result.protectedParticipants.map(p => p.id)).toEqual(['passwords'])
    expect(result.protectedParticipants[0]).not.toHaveProperty('capturePreGateBinding')
    for (const name of P7_ROTATION_NATIVE_METHODS.filter(n => !n.startsWith('probe'))) {
      expect(options.nativeBridge[name]).not.toHaveBeenCalled()
    }
    for (const method of authMethods) expect(options.authStore[method]).not.toHaveBeenCalled()
    expect(result.protectedParticipants[0].prepare()).toBe(options.vaultStore)
  })

  it.each([null, { ...id, platform: 'web' }, { ...id, packageId: 'com.yubin.formyself.m2qa' }])('refuses non-P7 identity (%j) without touching the native bridge', async candidate => {
    const { options } = setup()
    options.resolveIdentity.mockResolvedValue(candidate)
    await expect(preflightP7Rotation(options)).rejects.toMatchObject(reason('P7_ROTATION_IDENTITY_UNVERIFIED'))
    expect(options.isNativePluginAvailable).not.toHaveBeenCalled()
    expect(options.nativeBridge.probeRotationCapability).not.toHaveBeenCalled()
  })

  it('refuses an unregistered P7 bridge, never falls back to M6 or JS-only operation', async () => {
    const { options } = setup()
    options.isNativePluginAvailable.mockReturnValue(false)
    await expect(preflightP7Rotation(options)).rejects.toMatchObject(reason('P7_ROTATION_BRIDGE_UNAVAILABLE'))
    expect(options.isNativePluginAvailable).toHaveBeenCalledTimes(1)
    expect(options.nativeBridge.probeState).not.toHaveBeenCalled()
  })

  it.each(P7_ROTATION_NATIVE_METHODS)('requires native method %s before probing', async method => {
    const { options } = setup()
    delete options.nativeBridge[method]
    await expect(preflightP7Rotation(options)).rejects.toMatchObject(reason('P7_ROTATION_BRIDGE_INCOMPLETE'))
  })

  it.each([
    { nonce: 'other-nonce' }, { packageId: 'com.yubin.formyself.m2qa' },
    { platform: 'web' }, { sqliteBridgeActivated: false }, { credentialRecoveryBound: false },
    { protocol: 'wrong' }, { activeGenerationId: '../unexpected' },
  ])('rejects malformed live attestation (%j)', async overrides => {
    const { options, proof } = setup()
    Object.assign(proof, overrides)
    await expect(preflightP7Rotation(options)).rejects.toMatchObject(reason('P7_ROTATION_PROOF_INVALID'))
    expect(options.nativeBridge.probeState).not.toHaveBeenCalled()
  })

  it.each([
    { activeGenerationId: 'gen-diverged' }, { state: 'PREPARED' }, { blocked: true },
    { recoveryAction: 'PENDING' }, { cleanupPendingParticipants: ['auth'] },
  ])('refuses non-clean or changed authority (%j)', async overrides => {
    const { options, state } = setup()
    Object.assign(state, overrides)
    await expect(preflightP7Rotation(options)).rejects.toMatchObject(reason('P7_ROTATION_AUTHORITY_NOT_READY'))
    expect(options.nativeBridge.beginRotationGateAndDrain).not.toHaveBeenCalled()
  })

  it('rejects missing Vault rollback before probing', async () => {
    const { options } = setup()
    delete options.vaultStore.rollbackPasswordRotation
    await expect(preflightP7Rotation(options)).rejects.toMatchObject(reason('P7_ROTATION_VAULT_INCOMPLETE'))
    expect(options.nativeBridge.probeRotationCapability).not.toHaveBeenCalled()
  })

  it('rejects owner that becomes stale while native proof is pending', async () => {
    const { options, proof } = setup()
    let alive = true
    options.assertCurrent.mockImplementation(() => { if (!alive) throw new Error('stale sensitive diagnostic') })
    options.nativeBridge.probeRotationCapability.mockImplementation(async () => { alive = false; return proof })
    await expect(preflightP7Rotation(options)).rejects.toMatchObject(reason('P7_ROTATION_OWNER_CHANGED'))
    expect(options.nativeBridge.probeState).not.toHaveBeenCalled()
  })

  it('normalizes timeout without returning a bridge or invoking mutations', async () => {
    const { options } = setup()
    options.nativeBridge.probeState.mockImplementation(() => new Promise(() => {}))
    await expect(preflightP7Rotation({ ...options, timeoutMs: 10 })).rejects.toMatchObject(reason('P7_ROTATION_STATE_PROBE_FAILED'))
    expect(options.nativeBridge.prepareRotationTransaction).not.toHaveBeenCalled()
  })
})
