import { afterEach, describe, expect, it, vi } from 'vitest'
import { webcrypto } from 'node:crypto'
import { verifyP7PortableExportReadiness } from '../src/application/kanataP7PortableExportReadiness.js'
import { P7_EXPORT_BRIDGE, P7_EXPORT_PROTOCOL } from '../src/application/kanataP7PortableExportPreflight.js'
import { KANATA_SCHEMA_005_FINGERPRINT } from '../src/features/chat/backup/portable/catalog.js'

afterEach(() => vi.unstubAllGlobals())
const packageId = 'com.yubin.formyself.p7qa'
function harness() {
  vi.stubGlobal('crypto', webcrypto)
  let epoch = '7'
  const exportBridge = {
    probeExportCapability: vi.fn(async ({ nonce }) => ({
      nonce, protocol: P7_EXPORT_PROTOCOL, platform: 'android', packageId, bridgeName: P7_EXPORT_BRIDGE,
      sqliteBridgeActivated: true, authoritativeHeadVerified: true, activeGenerationVerified: true,
      activeGenerationId: 'gen1', authoritativeHeadGenerationId: 'gen1', authoritativeHeadEpoch: epoch,
      restorePending: false, rotationPending: false, portableFormat: 1, portableProfile: 1,
      portableSchemaFingerprint: KANATA_SCHEMA_005_FINGERPRINT, writerGate: 'kanata-durable-writer',
      coversRealSqliteWriters: true, supportsDrainAndPinnedSqlCipherSnapshot: true,
      destination: 'android-saf-create-document', supportsScopedContentUriWrite: true, supportsNativeStreamWrite: true,
    })),
    exportBackup: vi.fn(),
  }
  const challengeId = 'challenge_123456789'
  const credentialBridge = {
    beginCurrentCredentialProof: vi.fn(async request => ({
      ...request, challengeId, salt: 'AQIDBAUGBwgJCgsMDQ4PEA==',
    })),
    verifyCurrentCredentialProof: vi.fn(async ({ kek, ...request }) => ({ ...request, verified: /^[a-f0-9]{64}$/.test(kek) })),
    cancelCurrentCredentialProof: vi.fn(),
  }
  return {
    changeEpoch: value => { epoch = value },
    input: {
      exportBridge, credentialBridge, bridgeName: P7_EXPORT_BRIDGE, isNativePluginAvailable: () => true,
      resolveIdentity: async () => ({ status: 'p7-unavailable', platform: 'android', packageId, isP7Qa: true }),
      createNonce: () => webcrypto.randomUUID(), assertCurrent: () => {}, password: 'synthetic-test-password',
      binding: { purpose: 'backup-export', ownerId: 'owner1', sessionRevision: 1, authoritativeEpoch: 7,
        generationId: 'gen1', sequence: 1, recordDigest: 'a'.repeat(64) },
    },
  }
}

describe('unwired P7 export readiness integration', () => {
  it('runs both real JS contracts, uses fresh nonces and returns no export token', async () => {
    const { input } = harness()
    expect(await verifyP7PortableExportReadiness(input)).toEqual({
      credentialVerified: true, activeGenerationId: 'gen1', authoritativeHeadEpoch: '7',
    })
    expect(new Set([
      ...input.exportBridge.probeExportCapability.mock.calls.map(([request]) => request.nonce),
      input.credentialBridge.beginCurrentCredentialProof.mock.calls[0][0].nonce,
    ]).size).toBe(3)
    expect(input.exportBridge.exportBackup).not.toHaveBeenCalled()
    expect(JSON.stringify(input.credentialBridge.verifyCurrentCredentialProof.mock.calls)).not.toContain(input.password)
  })

  it('does not request credential proof when the native export bridge is missing', async () => {
    const { input } = harness()
    await expect(verifyP7PortableExportReadiness({ ...input, isNativePluginAvailable: () => false }))
      .rejects.toMatchObject({ reason: 'BRIDGE_UNAVAILABLE' })
    expect(input.credentialBridge.beginCurrentCredentialProof).not.toHaveBeenCalled()
  })

  it.each(['8', '9007199254740993'])('does not accept a stale or unrepresentable epoch %s', async epoch => {
    const { input, changeEpoch } = harness()
    changeEpoch(epoch)
    await expect(verifyP7PortableExportReadiness(input)).rejects.toMatchObject({ reason: 'CREDENTIAL_HEAD_MISMATCH' })
    expect(input.credentialBridge.beginCurrentCredentialProof).not.toHaveBeenCalled()
  })

  it('checks the head again after the credential challenge', async () => {
    const { input, changeEpoch } = harness()
    const verify = input.credentialBridge.verifyCurrentCredentialProof.getMockImplementation()
    input.credentialBridge.verifyCurrentCredentialProof.mockImplementation(request => {
      changeEpoch('8')
      return verify(request)
    })
    await expect(verifyP7PortableExportReadiness(input)).rejects.toMatchObject({ reason: 'HEAD_CHANGED_DURING_CREDENTIAL_CHECK' })
    expect(input.exportBridge.exportBackup).not.toHaveBeenCalled()
  })

  it('will not reuse credential authorization for another purpose', async () => {
    const { input } = harness()
    input.binding.purpose = 'rotation-prepare'
    await expect(verifyP7PortableExportReadiness(input)).rejects.toMatchObject({ reason: 'EXPORT_PURPOSE_REQUIRED' })
    expect(input.exportBridge.probeExportCapability).not.toHaveBeenCalled()
  })
})
