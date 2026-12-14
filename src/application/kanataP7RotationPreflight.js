// @ts-check
import { KANATA_P7_QA_PACKAGE_ID, resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'
import { isExactKanataP7Identity } from './kanataP7ProtectedChatRuntime.js'

export const P7_ROTATION_BRIDGE_NAME = 'KanataP7Rotation'
export const P7_ROTATION_PROTOCOL = 'kanata-p7-authoritative-rotation-v1'
export const P7_ROTATION_PARTICIPANT_IDS = Object.freeze(['auth', 'passwords', 'kanata-sqlite'])
export const P7_ROTATION_NATIVE_METHODS = Object.freeze([
  'probeRotationCapability', 'probeState', 'beginRotationGateAndDrain', 'prepareRotationTransaction',
  'commitRotationDecision', 'applyRotationTarget', 'finalizeRotationTransaction', 'cleanupRotationRetired',
  'readRotationRecoveryMaterial', 'confirmRotationCleanup', 'recoverRotationAuthoritative',
])

const javaScriptMethods = Object.freeze({
  capturePreGateBinding: 'capturePreGateRotationBinding',
  prepare: 'preparePasswordRotation',
  verifyTarget: 'verifyPasswordRotationTarget',
  commitTarget: 'commitPasswordRotation',
  verifyActiveTarget: 'verifyActivePasswordRotationTarget',
  rollbackPrepared: 'rollbackPasswordRotation',
  cleanupRetired: 'cleanupPasswordRotation',
})
const safeGenerationId = /^[a-z0-9][a-z0-9_-]{0,127}$/i

/** @param {string} reason */
function unavailable(reason) {
  return Object.assign(new Error('P7_SQLITE_ROTATION_UNAVAILABLE'), {
    code: 'P7_SQLITE_ROTATION_UNAVAILABLE', reason,
  })
}

/** @param {unknown} value @returns {value is Record<string, any>} */
function isRecord(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}

/** @param {unknown} value @param {readonly string[]} methods @param {string} reason */
function requireMethods(value, methods, reason) {
  if (!isRecord(value) || methods.some(method => typeof value[method] !== 'function')) throw unavailable(reason)
  return value
}

/** @param {() => void} assertCurrent */
function assertOwner(assertCurrent) {
  try { assertCurrent() } catch { throw unavailable('P7_ROTATION_OWNER_CHANGED') }
}

/** @template T @param {() => T | Promise<T>} action @param {number} timeoutMs @param {string} reason */
async function boundedProbe(action, timeoutMs, reason) {
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let timeout
  try {
    return await Promise.race([
      Promise.resolve().then(action),
      new Promise((_, reject) => { timeout = setTimeout(() => reject(unavailable(reason)), timeoutMs) }),
    ])
  } catch { throw unavailable(reason) }
  finally { if (timeout !== undefined) clearTimeout(timeout) }
}

/**
 * Read-only preflight for a NEW rotation; not for recovery of a pending transaction.
 * An eventual caller must run this inside the current authenticated owner's lease and
 * hand the returned protected participants to the existing coordinator. That coordinator
 * adds Auth and native SQLite itself. No transport is registered or selected implicitly.
 *
 * The proposed P7 bridge must echo the nonce and attest verified active generation, plus
 * a bound, durable credential/recovery path. Caller-supplied callbacks must not synthesize
 * this attestation. Missing, stale, malformed, or busy authority must refuse before writes.
 *
 * @param {{
 *  nativeBridge: unknown,
 *  isNativePluginAvailable: (name: string) => boolean,
 *  authStore: unknown,
 *  vaultStore: unknown,
 *  assertCurrent: () => void,
 *  resolveIdentity?: () => Promise<unknown>,
 *  createNonce?: () => string,
 *  timeoutMs?: number,
 * }} options
 */
export async function preflightP7Rotation({
  nativeBridge, isNativePluginAvailable, authStore, vaultStore, assertCurrent,
  resolveIdentity = resolveKanataChatEntryIdentity,
  createNonce = () => globalThis.crypto.randomUUID(), timeoutMs = 3000,
}) {
  if (typeof assertCurrent !== 'function') throw unavailable('P7_ROTATION_OWNER_REQUIRED')
  const budget = Number.isSafeInteger(timeoutMs) && timeoutMs > 0 && timeoutMs <= 3000 ? timeoutMs : 3000
  assertOwner(assertCurrent)
  const identity = await boundedProbe(resolveIdentity, budget, 'P7_ROTATION_IDENTITY_UNVERIFIED')
  assertOwner(assertCurrent)
  if (!isExactKanataP7Identity(identity)) throw unavailable('P7_ROTATION_IDENTITY_UNVERIFIED')

  let registered
  try { registered = isNativePluginAvailable(P7_ROTATION_BRIDGE_NAME) }
  catch { throw unavailable('P7_ROTATION_BRIDGE_UNAVAILABLE') }
  if (registered !== true) throw unavailable('P7_ROTATION_BRIDGE_UNAVAILABLE')
  const bridge = requireMethods(nativeBridge, P7_ROTATION_NATIVE_METHODS, 'P7_ROTATION_BRIDGE_INCOMPLETE')
  requireMethods(authStore, Object.values(javaScriptMethods), 'P7_ROTATION_AUTH_INCOMPLETE')
  const vault = requireMethods(vaultStore, Object.values(javaScriptMethods).filter(method => method !== 'capturePreGateRotationBinding'), 'P7_ROTATION_VAULT_INCOMPLETE')

  let nonce
  try { nonce = createNonce() } catch { throw unavailable('P7_ROTATION_NONCE_INVALID') }
  if (typeof nonce !== 'string' || !/^[A-Za-z0-9_-]{16,128}$/.test(nonce)) throw unavailable('P7_ROTATION_NONCE_INVALID')
  const proof = await boundedProbe(() => bridge.probeRotationCapability({ nonce }), budget, 'P7_ROTATION_PROBE_FAILED')
  assertOwner(assertCurrent)
  if (!isRecord(proof)
      || proof.nonce !== nonce || proof.protocol !== P7_ROTATION_PROTOCOL
      || proof.packageId !== KANATA_P7_QA_PACKAGE_ID || proof.platform !== 'android'
      || proof.sqliteBridgeActivated !== true || proof.credentialRecoveryBound !== true
      || typeof proof.activeGenerationId !== 'string' || !safeGenerationId.test(proof.activeGenerationId)) {
    throw unavailable('P7_ROTATION_PROOF_INVALID')
  }
  const state = await boundedProbe(() => bridge.probeState(), budget, 'P7_ROTATION_STATE_PROBE_FAILED')
  assertOwner(assertCurrent)
  if (!isRecord(state) || state.initialized !== true || state.blocked !== false
      || state.recoveryAction !== 'READY' || state.state !== 'FINALIZED'
      || state.activeGenerationId !== proof.activeGenerationId
      || !Array.isArray(state.cleanupPendingParticipants) || state.cleanupPendingParticipants.length !== 0) {
    throw unavailable('P7_ROTATION_AUTHORITY_NOT_READY')
  }

  /** @type {Record<string, unknown>} */
  const participant = { id: 'passwords' }
  for (const [name, method] of Object.entries(javaScriptMethods)) {
    if (typeof vault[method] === 'function') participant[name] = vault[method].bind(vault)
  }
  return Object.freeze({
    nativeBridge: bridge,
    activeGenerationId: proof.activeGenerationId,
    expectedParticipantIds: P7_ROTATION_PARTICIPANT_IDS,
    protectedParticipants: Object.freeze([Object.freeze(participant)]),
  })
}
