import { describe, expect, it, vi } from 'vitest'
import {
  P7_EXPORT_BRIDGE, P7_EXPORT_PROTOCOL, preflightP7PortableExport,
} from '../src/application/kanataP7PortableExportPreflight.js'
import { KANATA_SCHEMA_005_FINGERPRINT } from '../src/features/chat/backup/portable/catalog.js'

const identity = { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
const nonce = 'abcdefghijklmnop'
function setup(proofOverrides = {}) {
  const nativeBridge = {
    probeExportCapability: vi.fn(async () => ({
      nonce, protocol: P7_EXPORT_PROTOCOL, platform: 'android', packageId: identity.packageId,
      bridgeName: P7_EXPORT_BRIDGE, sqliteBridgeActivated: true,
      authoritativeHeadVerified: true, activeGenerationVerified: true, activeGenerationId: 'gen_01',
      authoritativeHeadGenerationId: 'gen_01', authoritativeHeadEpoch: '9007199254740993',
      restorePending: false, rotationPending: false,
      portableFormat: 1, portableProfile: 1, portableSchemaFingerprint: KANATA_SCHEMA_005_FINGERPRINT,
      writerGate: 'kanata-durable-writer', coversRealSqliteWriters: true,
      supportsDrainAndPinnedSqlCipherSnapshot: true,
      destination: 'android-saf-create-document', supportsScopedContentUriWrite: true, supportsNativeStreamWrite: true,
      ...proofOverrides,
    })),
    exportBackup: vi.fn(),
    acquireWriterGate: vi.fn(),
    openSafPicker: vi.fn(),
  }
  return {
    bridgeName: P7_EXPORT_BRIDGE, nativeBridge,
    isNativePluginAvailable: vi.fn(() => true), assertCurrent: vi.fn(),
    resolveIdentity: vi.fn(async () => identity), createNonce: () => nonce,
  }
}

describe('P7 KPB1 export preflight', () => {
  it('only probes and returns the exact immutable authority binding without losing epoch precision', async () => {
    const opts = setup()
    const binding = await preflightP7PortableExport(opts)
    expect(binding).toEqual({ activeGenerationId: 'gen_01', authoritativeHeadEpoch: '9007199254740993' })
    expect(Object.isFrozen(binding)).toBe(true)
    expect(opts.nativeBridge.probeExportCapability).toHaveBeenCalledExactlyOnceWith({ nonce })
    expect(opts.isNativePluginAvailable).toHaveBeenCalledExactlyOnceWith(P7_EXPORT_BRIDGE)
    for (const sideEffect of ['exportBackup', 'acquireWriterGate', 'openSafPicker']) {
      expect(opts.nativeBridge[sideEffect]).not.toHaveBeenCalled()
    }
  })

  it.each(['KanataM6SyntheticPortable', 'KanataM6RestoreBridge', 'Filesystem'])('refuses %s without checking registration or probing', async bridgeName => {
    const opts = setup()
    await expect(preflightP7PortableExport({ ...opts, bridgeName })).rejects.toMatchObject({ reason: 'BRIDGE_NOT_P7' })
    expect(opts.isNativePluginAvailable).not.toHaveBeenCalled()
    expect(opts.nativeBridge.probeExportCapability).not.toHaveBeenCalled()
  })

  it.each([
    [{ nonce: 'stale-response-nonce' }, 'PROOF_INVALID'],
    [{ bridgeName: 'KanataM6SyntheticPortable' }, 'PROOF_INVALID'],
    [{ packageId: 'com.yubin.formyself.m2qa' }, 'PROOF_INVALID'],
    [{ authoritativeHeadGenerationId: 'stale' }, 'AUTHORITY_NOT_READY'],
    [{ authoritativeHeadEpoch: 1 }, 'AUTHORITY_NOT_READY'],
    [{ authoritativeHeadEpoch: '9223372036854775808' }, 'AUTHORITY_NOT_READY'],
    [{ activeGenerationVerified: false }, 'AUTHORITY_NOT_READY'],
    [{ restorePending: true }, 'AUTHORITY_NOT_READY'],
    [{ rotationPending: undefined }, 'AUTHORITY_NOT_READY'],
    [{ portableProfile: 0xff01 }, 'PORTABLE_CODEC_NOT_READY'],
    [{ portableSchemaFingerprint: 'other' }, 'PORTABLE_CODEC_NOT_READY'],
    [{ writerGate: 'synthetic' }, 'WRITER_GATE_NOT_READY'],
    [{ coversRealSqliteWriters: false }, 'WRITER_GATE_NOT_READY'],
    [{ supportsDrainAndPinnedSqlCipherSnapshot: false }, 'WRITER_GATE_NOT_READY'],
    [{ destination: 'filesystem' }, 'SAF_NOT_READY'],
    [{ supportsScopedContentUriWrite: false }, 'SAF_NOT_READY'],
  ])('fails closed for %j', async (fields, reason) => {
    await expect(preflightP7PortableExport(setup(fields))).rejects.toMatchObject({ reason })
  })

  it('refuses non-P7 JS entry identity before touching native registration', async () => {
    const opts = setup()
    await expect(preflightP7PortableExport({
      ...opts, resolveIdentity: async () => ({ ...identity, isP7Qa: false }),
    })).rejects.toMatchObject({ reason: 'P7_IDENTITY_UNVERIFIED' })
    expect(opts.isNativePluginAvailable).not.toHaveBeenCalled()
  })

  it('refuses if authenticated ownership changes during the probe', async () => {
    const opts = setup()
    opts.assertCurrent.mockImplementationOnce(() => {}).mockImplementationOnce(() => {})
      .mockImplementation(() => { throw new Error('lease changed') })
    await expect(preflightP7PortableExport(opts)).rejects.toMatchObject({ reason: 'OWNER_UNVERIFIED' })
  })

  it('bounds a non-settling native read', async () => {
    const opts = setup()
    opts.nativeBridge.probeExportCapability.mockImplementation(() => new Promise(() => {}))
    await expect(preflightP7PortableExport({ ...opts, timeoutMs: 10 })).rejects.toMatchObject({ reason: 'PROBE_FAILED' })
  })
})
