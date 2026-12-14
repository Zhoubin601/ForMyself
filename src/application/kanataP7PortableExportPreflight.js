// @ts-check
import { KANATA_P7_QA_PACKAGE_ID, resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'
import { isExactKanataP7Identity } from './kanataP7ProtectedChatRuntime.js'
import { KANATA_SCHEMA_005_FINGERPRINT } from '../features/chat/backup/portable/catalog.js'
import { PORTABLE_FORMAT_VERSION, PORTABLE_PRODUCTION_PROFILE } from '../features/chat/backup/portable/constants.js'

export const P7_EXPORT_BRIDGE = 'KanataP7PortableExport'
export const P7_EXPORT_PROTOCOL = 'kanata-p7-authoritative-portable-export-v1'
const safeId = /^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$/
const epochPattern = /^(0|[1-9][0-9]{0,18})$/

/** @param {string} reason */
const unavailable = reason => Object.assign(new Error('P7_KPB1_EXPORT_UNAVAILABLE'), {
  code: 'P7_KPB1_EXPORT_UNAVAILABLE', reason,
})
/** @param {unknown} value @returns {value is Record<string, unknown>} */
const isRecord = value => value !== null && typeof value === 'object' && !Array.isArray(value)
/** @param {unknown} epoch */
const validEpoch = epoch => typeof epoch === 'string' && epochPattern.test(epoch)
  && BigInt(epoch) <= 9223372036854775807n

/** @template T @param {() => T | Promise<T>} read @param {number} budget @param {string} reason */
async function bounded(read, budget, reason) {
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let timer
  try {
    return await Promise.race([
      Promise.resolve().then(read),
      new Promise((_, reject) => { timer = setTimeout(() => reject(unavailable(reason)), budget) }),
    ])
  } catch { throw unavailable(reason) }
  finally { clearTimeout(timer) }
}

/**
 * Read-only preflight for an authenticated owner. The proposed native probe must read
 * all authority fields under the same fence and must not select a file, request permissions,
 * acquire a write lease, or create a snapshot. Checks SAF support, not permission to a URI.
 * Its result is advisory: any future exporter must reacquire the real writer gate, drain
 * writers, compare the bound generation and epoch again, open a pinned SQLCipher snapshot
 * atomically with that check, and validate the user-selected SAF destination before writing.
 * No native transport is registered here and the existing synthetic codec is not used.
 * @param {{
 *   bridgeName: unknown,
 *   nativeBridge: unknown,
 *   isNativePluginAvailable: (name: string) => boolean,
 *   assertCurrent: () => void,
 *   resolveIdentity?: () => Promise<unknown>,
 *   createNonce?: () => string,
 *   timeoutMs?: number,
 * }} options
 */
export async function preflightP7PortableExport({
  bridgeName, nativeBridge, isNativePluginAvailable, assertCurrent,
  resolveIdentity = resolveKanataChatEntryIdentity,
  createNonce = () => globalThis.crypto.randomUUID(), timeoutMs = 3000,
}) {
  const assertOwner = () => {
    try { assertCurrent() } catch { throw unavailable('OWNER_UNVERIFIED') }
  }
  const budget = Number.isSafeInteger(timeoutMs) && timeoutMs > 0 && timeoutMs <= 3000 ? timeoutMs : 3000
  assertOwner()
  const identity = await bounded(resolveIdentity, budget, 'P7_IDENTITY_UNVERIFIED')
  assertOwner()
  if (!isExactKanataP7Identity(identity)) throw unavailable('P7_IDENTITY_UNVERIFIED')
  // Positive allowlist excludes all M6 restore, synthetic portable, and legacy file bridges.
  if (bridgeName !== P7_EXPORT_BRIDGE) throw unavailable('BRIDGE_NOT_P7')
  let registered
  try { registered = isNativePluginAvailable(P7_EXPORT_BRIDGE) }
  catch { throw unavailable('BRIDGE_UNAVAILABLE') }
  if (registered !== true || !isRecord(nativeBridge) || typeof nativeBridge.probeExportCapability !== 'function') {
    throw unavailable('BRIDGE_UNAVAILABLE')
  }
  const bridge = /** @type {{probeExportCapability(input: {nonce: string}): Promise<unknown>}} */ (nativeBridge)
  let nonce
  try { nonce = createNonce() } catch { throw unavailable('NONCE_INVALID') }
  if (typeof nonce !== 'string' || !/^[A-Za-z0-9_-]{16,128}$/.test(nonce)) throw unavailable('NONCE_INVALID')
  const proof = await bounded(() => bridge.probeExportCapability({ nonce }), budget, 'PROBE_FAILED')
  assertOwner()
  if (!isRecord(proof) || proof.nonce !== nonce || proof.protocol !== P7_EXPORT_PROTOCOL
      || proof.platform !== 'android' || proof.packageId !== KANATA_P7_QA_PACKAGE_ID
      || proof.bridgeName !== P7_EXPORT_BRIDGE || proof.sqliteBridgeActivated !== true) {
    throw unavailable('PROOF_INVALID')
  }
  if (proof.authoritativeHeadVerified !== true || proof.activeGenerationVerified !== true
      || typeof proof.activeGenerationId !== 'string' || !safeId.test(proof.activeGenerationId)
      || proof.authoritativeHeadGenerationId !== proof.activeGenerationId
      || !validEpoch(proof.authoritativeHeadEpoch)
      || proof.restorePending !== false || proof.rotationPending !== false) {
    throw unavailable('AUTHORITY_NOT_READY')
  }
  if (proof.portableFormat !== PORTABLE_FORMAT_VERSION || proof.portableProfile !== PORTABLE_PRODUCTION_PROFILE
      || proof.portableSchemaFingerprint !== KANATA_SCHEMA_005_FINGERPRINT) {
    throw unavailable('PORTABLE_CODEC_NOT_READY')
  }
  if (proof.writerGate !== 'kanata-durable-writer' || proof.coversRealSqliteWriters !== true
      || proof.supportsDrainAndPinnedSqlCipherSnapshot !== true) {
    throw unavailable('WRITER_GATE_NOT_READY')
  }
  if (proof.destination !== 'android-saf-create-document' || proof.supportsScopedContentUriWrite !== true
      || proof.supportsNativeStreamWrite !== true) {
    throw unavailable('SAF_NOT_READY')
  }
  return Object.freeze({
    activeGenerationId: proof.activeGenerationId,
    authoritativeHeadEpoch: /** @type {string} */ (proof.authoritativeHeadEpoch),
  })
}
