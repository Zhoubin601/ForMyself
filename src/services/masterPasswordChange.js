// @ts-check
import { sha256Text } from '../shared/crypto/sha256Text.js'

export const MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION = 1

export const ROTATION_TX_STATE = Object.freeze({
  OPEN: 'OPEN',
  GATE: 'GATE',
  PREPARED: 'PREPARED',
  DECISION: 'DECISION',
  FINALIZED: 'FINALIZED',
  CLEANUP: 'CLEANUP',
  ROLLBACK_FAILED: 'ROLLBACK_FAILED',
})

/**
 * @param {string} code
 * @param {string} message
 * @param {Record<string, unknown>} [extra]
 */
function rotationError(code, message, extra = {}) {
  return Object.assign(new Error(message || code), { code, ...extra })
}

/**
 * Deterministic canonical JSON stringify with sorted object keys so preparedDigest is immutable & reproducible.
 * @param {unknown} value
 * @returns {string}
 */
export function canonicalJson(value) {
  if (value === null || typeof value !== 'object') {
    return JSON.stringify(value)
  }
  if (Array.isArray(value)) {
    return `[${value.map(item => canonicalJson(item)).join(',')}]`
  }
  const record = /** @type {Record<string, unknown>} */ (value)
  const keys = Object.keys(record).sort()
  return `{${keys.map(k => `${JSON.stringify(k)}:${canonicalJson(record[k])}`).join(',')}}`
}

/**
 * Compute immutable preparedDigest binding transaction identity, owner, epoch, protocolVersion,
 * ordered participant list, and each participant's previous/target slot descriptors.
 * @param {{
 *   transactionId: string,
 *   ownerId: string,
 *   epoch: number,
 *   protocolVersion?: number,
 *   participants: string[],
 *   slots: Record<string, {
 *     participantId: string,
 *     previousSlot: string,
 *     targetSlot: string,
 *     previousDigest?: string,
 *     targetDigest: string,
 *     metadata?: Record<string, unknown>,
 *   }>,
 * }} binding
 */
export function computeRotationPreparedDigest(binding) {
  const payload = {
    protocolVersion: binding.protocolVersion ?? MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
    transactionId: binding.transactionId,
    ownerId: binding.ownerId,
    epoch: binding.epoch,
    participants: [...binding.participants],
    slots: Object.fromEntries(
      binding.participants.map(id => {
        const s = binding.slots[id]
        return [id, {
          participantId: s.participantId,
          previousSlot: s.previousSlot,
          targetSlot: s.targetSlot,
          previousDigest: s.previousDigest ?? '',
          targetDigest: s.targetDigest,
          metadata: s.metadata ?? {},
        }]
      }),
    ),
  }
  return sha256Text(`ForMyself/MasterPasswordRotation/Prepared/v1\0${canonicalJson(payload)}`)
}

export const NATIVE_ROTATION_TX_KIND = 'kanata-master-password-rotation'
export const NATIVE_ROTATION_TX_SCOPE = 'master-password-rotation-v1'

const VALID_ROTATION_STATES = new Set(Object.values(ROTATION_TX_STATE))
const VALID_NATIVE_STATES = new Set(['GATE', 'PREPARED', 'DECISION', 'FINALIZED'])
const VALID_DIRECTIONS = new Set(['', 'previous', 'target'])
const VALID_CLEANUP_STATUSES = new Set(['NONE', 'PENDING', 'COMPLETE'])
const BLOCKING_NATIVE_RECOVERY_ACTIONS = new Set([
  'BLOCKED_CORRUPT_OR_UNKNOWN',
  'BLOCKED_LEGACY_CONFLICT',
  'BLOCKED_LEGACY_PENDING',
])

/**
 * Normalize and validate a persisted JS rotation control record.
 * Never allows unknown protocol versions or malformed shapes to silently pass as clean.
 * @param {string | null | undefined} raw
 */
export function parseRotationControlRecord(raw) {
  if (raw === null || raw === undefined || raw === '') return null
  if (typeof raw !== 'string') {
    throw rotationError('ROTATION_CONTROL_CORRUPT', 'Rotation control record must be JSON string')
  }
  let parsed
  try {
    parsed = JSON.parse(raw)
  } catch {
    throw rotationError('ROTATION_CONTROL_CORRUPT', 'Rotation control record is invalid JSON')
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw rotationError('ROTATION_CONTROL_CORRUPT', 'Rotation control record must be an object')
  }
  if (parsed.protocolVersion !== MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION) {
    throw rotationError(
      'UNSUPPORTED_ROTATION_PROTOCOL_VERSION',
      `UNSUPPORTED_ROTATION_PROTOCOL_VERSION:${parsed.protocolVersion}`,
    )
  }
  if (!VALID_ROTATION_STATES.has(parsed.state) || typeof parsed.transactionId !== 'string' || !parsed.transactionId) {
    throw rotationError('ROTATION_CONTROL_CORRUPT', 'Invalid rotation state or transactionId')
  }
  if (typeof parsed.ownerId !== 'string' || !parsed.ownerId || !Number.isSafeInteger(parsed.epoch) || parsed.epoch < 0) {
    throw rotationError('ROTATION_CONTROL_CORRUPT', 'Invalid rotation ownerId or epoch')
  }
  if (!Array.isArray(parsed.participants) || parsed.participants.some((/** @type {unknown} */ id) => typeof id !== 'string' || !id)) {
    throw rotationError('ROTATION_CONTROL_CORRUPT', 'Invalid rotation participants')
  }
  if (parsed.slots !== undefined) {
    if (typeof parsed.slots !== 'object' || parsed.slots === null || Array.isArray(parsed.slots)) {
      throw rotationError('ROTATION_CONTROL_CORRUPT', 'Invalid rotation slots')
    }
    for (const [slotKey, slotVal] of Object.entries(parsed.slots)) {
      if (!slotVal || typeof slotVal !== 'object' || Array.isArray(slotVal) || slotVal.participantId !== slotKey) {
        throw rotationError('ROTATION_CONTROL_CORRUPT', `Invalid rotation slot descriptor for ${slotKey}`)
      }
    }
  }
  if (parsed.decisionDirection !== undefined && !VALID_DIRECTIONS.has(parsed.decisionDirection)) {
    throw rotationError('ROTATION_CONTROL_CORRUPT', 'Invalid rotation decisionDirection')
  }
  if (parsed.scope !== NATIVE_ROTATION_TX_SCOPE) {
    throw rotationError('ROTATION_CONTROL_SCOPE_INVALID', 'Invalid or missing rotation control scope')
  }
  return parsed
}

/**
 * Validate and extract Native durable control header from `KanataM6RestoreBridge.probeState()`.
 * Verifies all 8 binding fields (`txnId`, `ownerId`, `epoch`, `sequence`, `recordDigest`,
 * `preparedDigest`, `state`, `decisionDirection`) and rejects corrupted or contradictory envelopes.
 * @param {any} nativeProbe
 */
export function normalizeNativeRotationProbe(nativeProbe) {
  if (!nativeProbe || typeof nativeProbe !== 'object' || Array.isArray(nativeProbe)) {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_PROBE_UNAVAILABLE', header: null }
  }
  if (BLOCKING_NATIVE_RECOVERY_ACTIONS.has(nativeProbe.recoveryAction)) {
    return {
      valid: false,
      uninitializedClean: false,
      corruptOrLegacyBlocked: true,
      reasonCode: nativeProbe.reasonCode || nativeProbe.recoveryAction,
      header: null,
    }
  }
  if (nativeProbe.initialized !== true) {
    if (!nativeProbe.blocked && nativeProbe.recoveryAction === 'UNINITIALIZED') {
      return { valid: true, uninitializedClean: true, reasonCode: nativeProbe.reasonCode || 'NOT_INITIALIZED', header: null }
    }
    return {
      valid: false,
      uninitializedClean: false,
      reasonCode: nativeProbe.reasonCode || 'NATIVE_TX_CONTROL_NOT_INITIALIZED',
      header: null,
    }
  }

  const head = (nativeProbe.headRecord && typeof nativeProbe.headRecord === 'object' && !Array.isArray(nativeProbe.headRecord))
    ? nativeProbe.headRecord
    : null

  /** @param {string} field @param {string} [fallback] */
  const pickConsistentString = (field, fallback = '') => {
    const hasTop = Object.prototype.hasOwnProperty.call(nativeProbe, field) && nativeProbe[field] !== undefined && nativeProbe[field] !== null
    const hasHead = head ? (Object.prototype.hasOwnProperty.call(head, field) && head[field] !== undefined && head[field] !== null) : false
    if (hasTop && typeof nativeProbe[field] !== 'string') return { ok: false, value: '' }
    if (hasHead && typeof head[field] !== 'string') return { ok: false, value: '' }
    if (hasTop && hasHead && nativeProbe[field] !== head[field]) return { ok: false, value: '' }
    if (hasTop) return { ok: true, value: /** @type {string} */ (nativeProbe[field]) }
    if (hasHead) return { ok: true, value: /** @type {string} */ (head[field]) }
    return { ok: true, value: fallback }
  }

  /** @param {string} field @param {number} minVal */
  const pickConsistentInt = (field, minVal) => {
    const hasTop = Object.prototype.hasOwnProperty.call(nativeProbe, field) && nativeProbe[field] !== undefined && nativeProbe[field] !== null
    const hasHead = head ? (Object.prototype.hasOwnProperty.call(head, field) && head[field] !== undefined && head[field] !== null) : false
    const topVal = hasTop ? Number(nativeProbe[field]) : NaN
    const headVal = hasHead ? Number(head[field]) : NaN
    if (hasTop && (!Number.isSafeInteger(topVal) || topVal < minVal)) return { ok: false, value: -1 }
    if (hasHead && (!Number.isSafeInteger(headVal) || headVal < minVal)) return { ok: false, value: -1 }
    if (hasTop && hasHead && topVal !== headVal) return { ok: false, value: -1 }
    if (hasTop) return { ok: true, value: topVal }
    if (hasHead) return { ok: true, value: headVal }
    return { ok: false, value: -1 }
  }

  /** @param {string} field */
  const pickConsistentStringArray = field => {
    const hasTop = Object.prototype.hasOwnProperty.call(nativeProbe, field)
      && nativeProbe[field] !== undefined && nativeProbe[field] !== null
    const hasHead = head
      ? (Object.prototype.hasOwnProperty.call(head, field) && head[field] !== undefined && head[field] !== null)
      : false
    if (hasTop && !Array.isArray(nativeProbe[field])) return { ok: false, present: true, value: [] }
    if (hasHead && !Array.isArray(head[field])) return { ok: false, present: true, value: [] }
    /** @type {string[] | null} */
    const topArr = hasTop ? nativeProbe[field] : null
    /** @type {string[] | null} */
    const headArr = hasHead ? head[field] : null
    if (topArr && topArr.some(item => typeof item !== 'string' || !item)) return { ok: false, present: true, value: [] }
    if (headArr && headArr.some(item => typeof item !== 'string' || !item)) return { ok: false, present: true, value: [] }
    if (topArr && headArr && JSON.stringify(topArr) !== JSON.stringify(headArr)) {
      return { ok: false, present: true, value: [] }
    }
    return { ok: true, present: hasTop || hasHead, value: topArr || headArr || [] }
  }

  const stateRes = pickConsistentString('state')
  const txnIdRes = pickConsistentString('txnId')
  const ownerIdRes = pickConsistentString('ownerId')
  const epochRes = pickConsistentInt('epoch', 0)
  const seqRes = pickConsistentInt('sequence', 0)
  const recDigestRes = pickConsistentString('recordDigest')
  const prepDigestRes = pickConsistentString('preparedDigest', '')
  const dirRes = pickConsistentString('decisionDirection', '')
  const kindRes = pickConsistentString('kind', '')
  const scopeRes = pickConsistentString('scope', '')
  const cleanupStatusRes = pickConsistentString('cleanupStatus', '')
  const cleanupPendingRes = pickConsistentStringArray('cleanupPendingParticipants')
  const cleanupDoneRes = pickConsistentStringArray('cleanupCompletedParticipants')
  const explicitScopeMismatch = Boolean(
    head
    && Object.prototype.hasOwnProperty.call(nativeProbe, 'scope')
    && Object.prototype.hasOwnProperty.call(head, 'scope')
    && nativeProbe.scope !== head.scope,
  )
  const abortOnly = Boolean(
    Object.prototype.hasOwnProperty.call(nativeProbe, 'abortOnly')
      ? nativeProbe.abortOnly
      : head?.abortOnly,
  )

  if (!stateRes.ok || !VALID_NATIVE_STATES.has(stateRes.value)
    || !txnIdRes.ok || !txnIdRes.value
    || !ownerIdRes.ok || !ownerIdRes.value
    || !epochRes.ok
    || !seqRes.ok
    || (stateRes.value !== 'FINALIZED' && seqRes.value < 1)
    || !recDigestRes.ok || !recDigestRes.value
    || !prepDigestRes.ok
    || !dirRes.ok || !VALID_DIRECTIONS.has(dirRes.value)
    || !kindRes.ok) {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CONTROL_HEADER_INVALID', header: null }
  }
  if (kindRes.value === NATIVE_ROTATION_TX_KIND) {
    if (!scopeRes.ok || explicitScopeMismatch || scopeRes.value !== NATIVE_ROTATION_TX_SCOPE) {
      return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CONTROL_SCOPE_INVALID', header: null }
    }
  } else if (!scopeRes.ok || explicitScopeMismatch) {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CONTROL_HEADER_INVALID', header: null }
  }

  const state = stateRes.value
  const decisionDirection = dirRes.value
  if ((state === 'GATE' || state === 'PREPARED') && decisionDirection !== '') {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CONTROL_HEADER_INVALID', header: null }
  }
  if (state === 'DECISION' && decisionDirection !== 'previous' && decisionDirection !== 'target') {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CONTROL_HEADER_INVALID', header: null }
  }
  if (kindRes.value === NATIVE_ROTATION_TX_KIND && !abortOnly
    && (state === 'PREPARED' || ((state === 'DECISION' || state === 'FINALIZED') && decisionDirection === 'target'))
    && !prepDigestRes.value) {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_PREPARED_DIGEST_MISSING', header: null }
  }

  const normalizedCleanupStatus = cleanupStatusRes.ok
    ? (cleanupStatusRes.value || 'NONE')
    : ''
  if (!cleanupStatusRes.ok || !VALID_CLEANUP_STATUSES.has(normalizedCleanupStatus)
    || !cleanupPendingRes.ok || !cleanupDoneRes.ok) {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CLEANUP_STATE_INVALID', header: null }
  }
  const cleanupPendingParticipants = cleanupPendingRes.value
  const cleanupCompletedParticipants = cleanupDoneRes.value
  if (kindRes.value === NATIVE_ROTATION_TX_KIND) {
    if (state === 'FINALIZED') {
      if (normalizedCleanupStatus !== 'PENDING' && normalizedCleanupStatus !== 'COMPLETE') {
        return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CLEANUP_STATE_INVALID', header: null }
      }
      if (normalizedCleanupStatus === 'PENDING') {
        if (!nativeProbe.blocked || nativeProbe.recoveryAction === 'READY' || cleanupPendingParticipants.length === 0) {
          return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CLEANUP_STATE_INVALID', header: null }
        }
      } else if (cleanupPendingParticipants.length > 0) {
        return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CLEANUP_STATE_INVALID', header: null }
      }
    } else if (normalizedCleanupStatus !== 'NONE'
      || cleanupPendingParticipants.length > 0
      || cleanupCompletedParticipants.length > 0) {
      return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CLEANUP_STATE_INVALID', header: null }
    }
  } else if (normalizedCleanupStatus === 'PENDING') {
    return { valid: false, uninitializedClean: false, reasonCode: 'NATIVE_CLEANUP_STATE_INVALID', header: null }
  }

  return {
    valid: true,
    uninitializedClean: false,
    reasonCode: nativeProbe.reasonCode || state,
    header: {
      state,
      txnId: txnIdRes.value,
      ownerId: ownerIdRes.value,
      epoch: epochRes.value,
      sequence: seqRes.value,
      recordDigest: recDigestRes.value,
      preparedDigest: prepDigestRes.value,
      decisionDirection,
      kind: kindRes.value,
      scope: scopeRes.value,
      abortOnly,
      cleanupStatus: /** @type {import('../application/contracts').RotationCleanupStatus} */ (normalizedCleanupStatus),
      cleanupPendingParticipants,
      cleanupCompletedParticipants,
      blocked: Boolean(nativeProbe.blocked),
      reasonCode: typeof nativeProbe.reasonCode === 'string' ? nativeProbe.reasonCode : state,
      recoveryAction: typeof nativeProbe.recoveryAction === 'string' ? nativeProbe.recoveryAction : '',
      activeGenerationId: typeof nativeProbe.activeGenerationId === 'string'
        ? nativeProbe.activeGenerationId
        : (typeof head?.activeGenerationId === 'string' ? head.activeGenerationId : ''),
    },
  }
}

/**
 * Validate JS record internal slot/preparedDigest integrity when in PREPARED/DECISION/non-abort FINALIZED.
 * @param {any} jsRecord
 */
function verifyJsPreparedDigest(jsRecord) {
  const needsPreparedDigest = jsRecord.state === ROTATION_TX_STATE.PREPARED
    || jsRecord.state === ROTATION_TX_STATE.DECISION
    || (jsRecord.state === ROTATION_TX_STATE.FINALIZED && jsRecord.abortOnly !== true)
  if (!needsPreparedDigest) {
    return { ok: true, reasonCode: '' }
  }
  if (typeof jsRecord.preparedDigest !== 'string' || !jsRecord.preparedDigest
    || !jsRecord.slots || typeof jsRecord.slots !== 'object' || Array.isArray(jsRecord.slots)) {
    return { ok: false, reasonCode: 'PREPARED_DIGEST_MISSING' }
  }
  /** @type {string[]} */
  const orderedIds = Array.isArray(jsRecord.participants) ? jsRecord.participants : []
  if (orderedIds.length === 0 || orderedIds.some(id => !jsRecord.slots[id])) {
    return { ok: false, reasonCode: 'PREPARED_DIGEST_MISMATCH' }
  }
  const recomputed = computeRotationPreparedDigest({
    transactionId: jsRecord.transactionId,
    ownerId: jsRecord.ownerId,
    epoch: jsRecord.epoch,
    protocolVersion: jsRecord.protocolVersion,
    participants: orderedIds,
    slots: jsRecord.slots,
  })
  if (recomputed !== jsRecord.preparedDigest) {
    return { ok: false, reasonCode: 'PREPARED_DIGEST_MISMATCH' }
  }
  return { ok: true, reasonCode: '' }
}

/**
 * Authoritative cross-layer JS / Native state reconciliation matrix.
 * Enforces:
 * - Native DECISION(target) is the single irreversible point of no return: even if JS stays PREPARED
 *   or absent, recovery & unlock converge strictly to target (rejecting old password).
 * - Cross-layer identity (`txnId`, `ownerId`, `epoch`, `preparedDigest`, `kind`) mismatches,
 *   stale transaction replays, JS target without Native decision, or corrupt/unverifiable Native probes
 *   Fail-Closed (`CONFLICT_BLOCKED`, `unlockMode: 'BLOCKED'`) and retain dual-slot materials.
 *
 * @param {{
 *   jsRecord?: any,
 *   jsParseError?: unknown,
 *   nativeProbe?: any,
 *   nativeProbeError?: unknown,
 *   bridgeAvailable?: boolean,
 * }} options
 */
export function reconcileCrossLayerRotationState({
  jsRecord = null,
  jsParseError = null,
  nativeProbe = null,
  nativeProbeError = null,
  bridgeAvailable = false,
} = {}) {
  /** @param {string} reasonCode @param {string} [authoritativeState] @param {Record<string, unknown>} [extra] */
  const conflictResult = (reasonCode, authoritativeState = 'CONFLICT', extra = {}) => ({
    status: /** @type {'CONFLICT_BLOCKED'} */ ('CONFLICT_BLOCKED'),
    pending: true,
    blocked: true,
    rollbackFailed: false,
    conflict: true,
    direction: /** @type {'blocked'} */ ('blocked'),
    unlockMode: /** @type {'BLOCKED'} */ ('BLOCKED'),
    action: /** @type {'BLOCKED'} */ ('BLOCKED'),
    reasonCode,
    authoritativeState,
    transactionId: jsRecord?.transactionId || '',
    ownerId: jsRecord?.ownerId || '',
    epoch: Number.isSafeInteger(jsRecord?.epoch) ? jsRecord.epoch : 0,
    jsRecord,
    nativeHeader: null,
    ...extra,
  })

  if (jsParseError) {
    const code = (jsParseError && typeof jsParseError === 'object' && 'code' in jsParseError && typeof jsParseError.code === 'string')
      ? jsParseError.code
      : 'ROTATION_CONTROL_CORRUPT'
    return conflictResult(code)
  }

  if (jsRecord && (jsRecord.state === ROTATION_TX_STATE.ROLLBACK_FAILED || jsRecord.rollbackFailed === true)) {
    return {
      status: /** @type {'ROLLBACK_FAILED'} */ ('ROLLBACK_FAILED'),
      pending: true,
      blocked: true,
      rollbackFailed: true,
      conflict: false,
      direction: /** @type {'previous'} */ ('previous'),
      unlockMode: /** @type {'BLOCKED'} */ ('BLOCKED'),
      action: /** @type {'BLOCKED'} */ ('BLOCKED'),
      reasonCode: 'ROTATION_ROLLBACK_FAILED_BLOCKED',
      authoritativeState: ROTATION_TX_STATE.ROLLBACK_FAILED,
      transactionId: jsRecord.transactionId,
      ownerId: jsRecord.ownerId,
      epoch: jsRecord.epoch,
      jsRecord,
      nativeHeader: null,
    }
  }

  const checkNative = Boolean(bridgeAvailable || nativeProbe !== null || nativeProbeError !== null)
  let nativeNorm = null
  if (checkNative) {
    if (nativeProbeError) {
      return conflictResult('NATIVE_PROBE_FAILED', 'UNVERIFIABLE')
    }
    nativeNorm = normalizeNativeRotationProbe(nativeProbe)
    if (!nativeNorm.valid) {
      return conflictResult(nativeNorm.reasonCode || 'NATIVE_PROBE_UNVERIFIABLE', 'UNVERIFIABLE')
    }
  }
  const nativeHeader = nativeNorm?.header || null
  const hasActiveJs = Boolean(jsRecord && jsRecord.state !== ROTATION_TX_STATE.OPEN)

  // No active JS rotation record.
  if (!hasActiveJs) {
    const isRotationCleanupPending = Boolean(
      nativeHeader
      && nativeHeader.kind === NATIVE_ROTATION_TX_KIND
      && nativeHeader.state === 'FINALIZED'
      && nativeHeader.cleanupStatus === 'PENDING',
    )
    if (!nativeHeader || (!nativeHeader.blocked && nativeHeader.state === 'FINALIZED' && !isRotationCleanupPending)) {
      return {
        status: /** @type {'CLEAN'} */ ('CLEAN'),
        pending: false,
        blocked: false,
        rollbackFailed: false,
        conflict: false,
        direction: /** @type {'none'} */ ('none'),
        unlockMode: /** @type {'ACTIVE'} */ ('ACTIVE'),
        action: /** @type {'NONE'} */ ('NONE'),
        reasonCode: 'CLEAN',
        authoritativeState: nativeHeader?.state || ROTATION_TX_STATE.OPEN,
        transactionId: '',
        ownerId: '',
        epoch: 0,
        cleanupStatus: nativeHeader?.cleanupStatus || 'NONE',
        cleanupPendingParticipants: nativeHeader?.cleanupPendingParticipants || [],
        cleanupCompletedParticipants: nativeHeader?.cleanupCompletedParticipants || [],
        jsRecord: jsRecord || null,
        nativeHeader,
      }
    }
    if (nativeHeader.kind !== NATIVE_ROTATION_TX_KIND) {
      return {
        status: /** @type {'NATIVE_NON_ROTATION_BLOCKED'} */ ('NATIVE_NON_ROTATION_BLOCKED'),
        pending: false,
        blocked: true,
        rollbackFailed: false,
        conflict: false,
        direction: /** @type {'none'} */ ('none'),
        unlockMode: /** @type {'ACTIVE'} */ ('ACTIVE'),
        action: /** @type {'NONE'} */ ('NONE'),
        reasonCode: nativeHeader.reasonCode || nativeHeader.recoveryAction || 'NATIVE_RESTORE_BLOCKED',
        authoritativeState: nativeHeader.state,
        transactionId: nativeHeader.txnId,
        ownerId: nativeHeader.ownerId,
        epoch: nativeHeader.epoch,
        cleanupStatus: nativeHeader.cleanupStatus,
        cleanupPendingParticipants: nativeHeader.cleanupPendingParticipants,
        cleanupCompletedParticipants: nativeHeader.cleanupCompletedParticipants,
        jsRecord: jsRecord || null,
        nativeHeader,
      }
    }
    if (nativeHeader.state === 'FINALIZED') {
      if (nativeHeader.cleanupStatus === 'PENDING') {
        if (nativeHeader.decisionDirection !== 'target' && nativeHeader.decisionDirection !== 'previous') {
          return conflictResult('NATIVE_FINALIZED_DIRECTION_INVALID', 'FINALIZED', { nativeHeader })
        }
        const dir = nativeHeader.decisionDirection === 'target' ? 'target' : 'previous'
        return {
          status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
          pending: true,
          blocked: true,
          rollbackFailed: false,
          conflict: false,
          direction: /** @type {'target' | 'previous'} */ (dir),
          unlockMode: dir === 'target' ? /** @type {'TARGET'} */ ('TARGET') : /** @type {'PREVIOUS'} */ ('PREVIOUS'),
          action: dir === 'target'
            ? /** @type {'RECOVER_TARGET_NATIVE_ONLY'} */ ('RECOVER_TARGET_NATIVE_ONLY')
            : /** @type {'RECOVER_PREVIOUS_NATIVE_ONLY'} */ ('RECOVER_PREVIOUS_NATIVE_ONLY'),
          reasonCode: dir === 'target'
            ? 'NATIVE_FINALIZED_TARGET_CLEANUP_PENDING'
            : 'NATIVE_FINALIZED_PREVIOUS_CLEANUP_PENDING',
          authoritativeState: 'FINALIZED',
          transactionId: nativeHeader.txnId,
          ownerId: nativeHeader.ownerId,
          epoch: nativeHeader.epoch,
          cleanupStatus: nativeHeader.cleanupStatus,
          cleanupPendingParticipants: nativeHeader.cleanupPendingParticipants,
          cleanupCompletedParticipants: nativeHeader.cleanupCompletedParticipants,
          jsRecord: null,
          nativeHeader,
        }
      }
      return conflictResult('NATIVE_FINALIZED_BLOCKED', 'FINALIZED', { nativeHeader })
    }
    if (nativeHeader.state === 'DECISION' && nativeHeader.decisionDirection === 'target') {
      return {
        status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
        pending: true,
        blocked: true,
        rollbackFailed: false,
        conflict: false,
        direction: /** @type {'target'} */ ('target'),
        unlockMode: /** @type {'TARGET'} */ ('TARGET'),
        action: /** @type {'RECOVER_TARGET_NATIVE_ONLY'} */ ('RECOVER_TARGET_NATIVE_ONLY'),
        reasonCode: 'NATIVE_DECISION_TARGET_JS_ABSENT',
        authoritativeState: 'DECISION',
        transactionId: nativeHeader.txnId,
        ownerId: nativeHeader.ownerId,
        epoch: nativeHeader.epoch,
        cleanupStatus: nativeHeader.cleanupStatus,
        cleanupPendingParticipants: nativeHeader.cleanupPendingParticipants,
        cleanupCompletedParticipants: nativeHeader.cleanupCompletedParticipants,
        jsRecord: null,
        nativeHeader,
      }
    }
    const isRecoverablePreviousNativeOnly = nativeHeader.state === 'GATE'
      || nativeHeader.state === 'PREPARED'
      || (nativeHeader.state === 'DECISION' && nativeHeader.decisionDirection === 'previous')
    if (!isRecoverablePreviousNativeOnly) {
      return conflictResult('NATIVE_UNEXPECTED_STATE_FOR_RECOVERY', nativeHeader.state, { nativeHeader })
    }
    return {
      status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
      pending: true,
      blocked: true,
      rollbackFailed: false,
      conflict: false,
      direction: /** @type {'previous'} */ ('previous'),
      unlockMode: /** @type {'PREVIOUS'} */ ('PREVIOUS'),
      action: /** @type {'RECOVER_PREVIOUS_NATIVE_ONLY'} */ ('RECOVER_PREVIOUS_NATIVE_ONLY'),
      reasonCode: `NATIVE_${nativeHeader.state}_JS_ABSENT`,
      authoritativeState: nativeHeader.state,
      transactionId: nativeHeader.txnId,
      ownerId: nativeHeader.ownerId,
      epoch: nativeHeader.epoch,
      cleanupStatus: nativeHeader.cleanupStatus,
      cleanupPendingParticipants: nativeHeader.cleanupPendingParticipants,
      cleanupCompletedParticipants: nativeHeader.cleanupCompletedParticipants,
      jsRecord: null,
      nativeHeader,
    }
  }

  // Active JS record exists: verify JS scope & preparedDigest before anything else.
  if (jsRecord.scope !== NATIVE_ROTATION_TX_SCOPE) {
    return conflictResult(
      jsRecord.scope === undefined || jsRecord.scope === '' ? 'ROTATION_CONTROL_SCOPE_INVALID' : 'CROSS_LAYER_SCOPE_MISMATCH',
      jsRecord.state,
      { nativeHeader },
    )
  }
  const digestCheck = verifyJsPreparedDigest(jsRecord)
  if (!digestCheck.ok) {
    return conflictResult(digestCheck.reasonCode, jsRecord.state, { nativeHeader })
  }

  // Pure JS mode (no Native bridge present).
  if (!checkNative) {
    const toTarget = (jsRecord.state === ROTATION_TX_STATE.DECISION || jsRecord.state === ROTATION_TX_STATE.FINALIZED)
      && jsRecord.decisionDirection === 'target'
    return {
      status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
      pending: true,
      blocked: true,
      rollbackFailed: false,
      conflict: false,
      direction: toTarget ? /** @type {'target'} */ ('target') : /** @type {'previous'} */ ('previous'),
      unlockMode: toTarget ? /** @type {'TARGET'} */ ('TARGET') : /** @type {'PREVIOUS'} */ ('PREVIOUS'),
      action: toTarget ? /** @type {'RECOVER_TARGET'} */ ('RECOVER_TARGET') : /** @type {'RECOVER_PREVIOUS'} */ ('RECOVER_PREVIOUS'),
      reasonCode: `JS_${jsRecord.state}`,
      authoritativeState: jsRecord.state,
      transactionId: jsRecord.transactionId,
      ownerId: jsRecord.ownerId,
      epoch: jsRecord.epoch,
      jsRecord,
      nativeHeader: null,
    }
  }

  // Cross-layer mode: Native bridge exists alongside active JS record.
  if (!nativeHeader) {
    // Active JS rotation record while Native control root is uninitialized -> Fail-Closed!
    return conflictResult('NATIVE_UNINITIALIZED_WITH_ACTIVE_JS_TX', jsRecord.state)
  }
  if (nativeHeader.kind !== NATIVE_ROTATION_TX_KIND) {
    return conflictResult('CROSS_LAYER_KIND_MISMATCH', nativeHeader.state, { nativeHeader })
  }
  if (nativeHeader.scope !== NATIVE_ROTATION_TX_SCOPE || jsRecord.scope !== nativeHeader.scope) {
    return conflictResult('CROSS_LAYER_SCOPE_MISMATCH', nativeHeader.state, { nativeHeader })
  }
  if (nativeHeader.txnId !== jsRecord.transactionId) {
    return conflictResult('CROSS_LAYER_TXN_ID_MISMATCH', nativeHeader.state, { nativeHeader })
  }
  if (nativeHeader.ownerId !== jsRecord.ownerId) {
    return conflictResult('CROSS_LAYER_OWNER_MISMATCH', nativeHeader.state, { nativeHeader })
  }
  if (nativeHeader.epoch !== jsRecord.epoch) {
    return conflictResult('CROSS_LAYER_EPOCH_MISMATCH', nativeHeader.state, { nativeHeader })
  }

  const boundNativePrep = jsRecord.slots?.['kanata-sqlite']?.metadata?.nativePreparedDigest || ''
  if (boundNativePrep && nativeHeader.state === 'GATE') {
    return conflictResult('NATIVE_STATE_REGRESSION_TO_GATE', nativeHeader.state, { nativeHeader })
  }
  const hasSqliteSlot = Boolean(jsRecord.slots && Object.prototype.hasOwnProperty.call(jsRecord.slots, 'kanata-sqlite'))
  const expectsNativePrepared = jsRecord.state !== ROTATION_TX_STATE.GATE
    && nativeHeader.state !== 'GATE'
    && !nativeHeader.abortOnly
    && (hasSqliteSlot || (Array.isArray(jsRecord.participants) && jsRecord.participants.includes('kanata-sqlite')))
    && !(jsRecord.state === ROTATION_TX_STATE.DECISION && jsRecord.decisionDirection === 'previous')
    && !(jsRecord.state === ROTATION_TX_STATE.FINALIZED && jsRecord.decisionDirection === 'previous')
  if (expectsNativePrepared && (!boundNativePrep || (nativeHeader.preparedDigest && boundNativePrep !== nativeHeader.preparedDigest))) {
    return conflictResult(
      boundNativePrep ? 'NATIVE_PREPARED_DIGEST_MISMATCH' : 'JS_NATIVE_PREPARED_DIGEST_MISSING',
      nativeHeader.state,
      { nativeHeader },
    )
  }
  if (boundNativePrep && nativeHeader.preparedDigest && boundNativePrep !== nativeHeader.preparedDigest) {
    return conflictResult('NATIVE_PREPARED_DIGEST_MISMATCH', nativeHeader.state, { nativeHeader })
  }

  // Native DECISION(target) or FINALIZED(target) -> authoritative irreversible target convergence!
  if ((nativeHeader.state === 'DECISION' || nativeHeader.state === 'FINALIZED')
    && nativeHeader.decisionDirection === 'target') {
    if (jsRecord.state === ROTATION_TX_STATE.PREPARED) {
      return {
        status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
        pending: true,
        blocked: true,
        rollbackFailed: false,
        conflict: false,
        direction: /** @type {'target'} */ ('target'),
        unlockMode: /** @type {'TARGET'} */ ('TARGET'),
        action: /** @type {'RECONCILE_TARGET_FROM_NATIVE'} */ ('RECONCILE_TARGET_FROM_NATIVE'),
        reasonCode: nativeHeader.state === 'FINALIZED' ? 'NATIVE_FINALIZED_TARGET_JS_PREPARED' : 'NATIVE_DECISION_TARGET_JS_PREPARED',
        authoritativeState: nativeHeader.state,
        transactionId: jsRecord.transactionId,
        ownerId: jsRecord.ownerId,
        epoch: jsRecord.epoch,
        jsRecord,
        nativeHeader,
      }
    }
    if ((jsRecord.state === ROTATION_TX_STATE.DECISION
      || jsRecord.state === ROTATION_TX_STATE.FINALIZED
      || jsRecord.state === ROTATION_TX_STATE.CLEANUP)
      && jsRecord.decisionDirection === 'target') {
      return {
        status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
        pending: true,
        blocked: true,
        rollbackFailed: false,
        conflict: false,
        direction: /** @type {'target'} */ ('target'),
        unlockMode: /** @type {'TARGET'} */ ('TARGET'),
        action: /** @type {'RECOVER_TARGET'} */ ('RECOVER_TARGET'),
        reasonCode: nativeHeader.state === 'FINALIZED' ? 'NATIVE_FINALIZED_TARGET_JS_PENDING' : 'NATIVE_DECISION_TARGET',
        authoritativeState: nativeHeader.state,
        transactionId: jsRecord.transactionId,
        ownerId: jsRecord.ownerId,
        epoch: jsRecord.epoch,
        cleanupStatus: nativeHeader.cleanupStatus,
        cleanupPendingParticipants: nativeHeader.cleanupPendingParticipants,
        cleanupCompletedParticipants: nativeHeader.cleanupCompletedParticipants,
        jsRecord,
        nativeHeader,
      }
    }
    return conflictResult('CROSS_LAYER_STATE_CONFLICT', nativeHeader.state, { nativeHeader })
  }

  // Native GATE / PREPARED -> only safe to converge to previous if JS has NOT claimed DECISION(target)/FINALIZED(target).
  if (nativeHeader.state === 'GATE' || nativeHeader.state === 'PREPARED') {
    const jsIsPreOrPrevious = jsRecord.state === ROTATION_TX_STATE.GATE
      || jsRecord.state === ROTATION_TX_STATE.PREPARED
      || ((jsRecord.state === ROTATION_TX_STATE.DECISION
        || jsRecord.state === ROTATION_TX_STATE.FINALIZED
        || jsRecord.state === ROTATION_TX_STATE.CLEANUP)
        && jsRecord.decisionDirection === 'previous')
    if (jsIsPreOrPrevious) {
      return {
        status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
        pending: true,
        blocked: true,
        rollbackFailed: false,
        conflict: false,
        direction: /** @type {'previous'} */ ('previous'),
        unlockMode: /** @type {'PREVIOUS'} */ ('PREVIOUS'),
        action: /** @type {'RECOVER_PREVIOUS'} */ ('RECOVER_PREVIOUS'),
        reasonCode: `NATIVE_${nativeHeader.state}_RECOVER_PREVIOUS`,
        authoritativeState: nativeHeader.state,
        transactionId: jsRecord.transactionId,
        ownerId: jsRecord.ownerId,
        epoch: jsRecord.epoch,
        cleanupStatus: nativeHeader.cleanupStatus,
        cleanupPendingParticipants: nativeHeader.cleanupPendingParticipants,
        cleanupCompletedParticipants: nativeHeader.cleanupCompletedParticipants,
        jsRecord,
        nativeHeader,
      }
    }
    return conflictResult('JS_DECIDED_WITHOUT_NATIVE_DECISION', nativeHeader.state, { nativeHeader })
  }

  // Native DECISION(previous) or FINALIZED(previous).
  if ((nativeHeader.state === 'DECISION' || nativeHeader.state === 'FINALIZED')
    && nativeHeader.decisionDirection === 'previous') {
    const jsIsPreOrPrevious = jsRecord.state === ROTATION_TX_STATE.GATE
      || jsRecord.state === ROTATION_TX_STATE.PREPARED
      || ((jsRecord.state === ROTATION_TX_STATE.DECISION
        || jsRecord.state === ROTATION_TX_STATE.FINALIZED
        || jsRecord.state === ROTATION_TX_STATE.CLEANUP)
        && jsRecord.decisionDirection === 'previous')
    if (jsIsPreOrPrevious) {
      return {
        status: /** @type {'PENDING_RECOVERY'} */ ('PENDING_RECOVERY'),
        pending: true,
        blocked: true,
        rollbackFailed: false,
        conflict: false,
        direction: /** @type {'previous'} */ ('previous'),
        unlockMode: /** @type {'PREVIOUS'} */ ('PREVIOUS'),
        action: /** @type {'RECOVER_PREVIOUS'} */ ('RECOVER_PREVIOUS'),
        reasonCode: 'NATIVE_PREVIOUS_CONVERGE',
        authoritativeState: nativeHeader.state,
        transactionId: jsRecord.transactionId,
        ownerId: jsRecord.ownerId,
        epoch: jsRecord.epoch,
        cleanupStatus: nativeHeader.cleanupStatus,
        cleanupPendingParticipants: nativeHeader.cleanupPendingParticipants,
        cleanupCompletedParticipants: nativeHeader.cleanupCompletedParticipants,
        jsRecord,
        nativeHeader,
      }
    }
    return conflictResult('CROSS_LAYER_DIRECTION_CONFLICT', nativeHeader.state, { nativeHeader })
  }

  return conflictResult('CROSS_LAYER_UNHANDLED_STATE', nativeHeader.state, { nativeHeader })
}

/**
 * Legacy simple reencryptor transaction path (preserved for existing unit/integration contracts).
 * @param {{
 *   currentPassword: string,
 *   newPassword: string,
 *   reencryptors?: Array<(password: string) => Promise<unknown> | unknown>,
 *   commit: (password: string) => Promise<any> | any,
 * }} options
 */
async function runLegacyReencryptTransaction({
  currentPassword,
  newPassword,
  reencryptors = [],
  commit,
}) {
  const completed = []
  try {
    for (const reencrypt of reencryptors) {
      completed.push(reencrypt)
      await reencrypt(newPassword)
    }
    return await commit(newPassword)
  } catch (error) {
    for (const reencrypt of [...completed].reverse()) {
      try {
        await reencrypt(currentPassword)
      } catch {
        if (error && typeof error === 'object') {
          /** @type {any} */ (error).rollbackFailed = true
        }
      }
    }
    throw error
  }
}

/**
 * Full cross-process recoverable M6-04 master password & KEK rotation transaction protocol:
 *   OPEN -> GATE -> PREPARED -> DECISION(target) -> FINALIZED -> CLEANUP -> OPEN
 *
 * Invariants:
 * - Pre-DECISION failure compensates prepared participants in strict reverse order, verifies
 *   previous slots remain readable with currentPassword, and sets `rollbackFailed = true`
 *   while keeping the application blocked if compensation fails.
 * - DECISION(target) is the single irreversible linearization point: after DECISION(target)
 *   is durable, rollback to previous is strictly forbidden; recovery converges forward to target.
 * - Previous slots are NEVER retired until FINALIZED is persisted and readback-verified.
 * - Supports both legacy `(reencryptors, commit)` callers and full M6-04 `(participants, durableControl)` callers.
 *
 * @param {{
 *   currentPassword: string,
 *   newPassword: string,
 *   reencryptors?: Array<(password: string) => Promise<unknown> | unknown>,
 *   commit?: (password: string) => Promise<any> | any,
 *   transactionId?: string,
 *   ownerId?: string,
 *   epoch?: number,
 *   protocolVersion?: number,
 *   participants?: Array<{
 *     id: string,
 *     prepare: (ctx: { transactionId: string, ownerId: string, epoch: number, currentPassword: string, newPassword: string, lease?: unknown, slots?: Record<string, any> }) => Promise<{
 *       participantId: string,
 *       previousSlot: string,
 *       targetSlot: string,
 *       previousDigest?: string,
 *       targetDigest: string,
 *       metadata?: Record<string, unknown>,
 *     }>,
 *     verifyTarget?: (ctx: { transactionId: string, newPassword: string, slot: any, lease?: unknown }) => Promise<void>,
 *     commitTarget: (ctx: { transactionId: string, newPassword: string, slot: any, lease?: unknown }) => Promise<any>,
 *     verifyActiveTarget?: (ctx: { transactionId: string, newPassword: string, slot: any, lease?: unknown }) => Promise<void>,
 *     rollbackPrepared: (ctx: { transactionId: string, currentPassword: string, slot: any, lease?: unknown }) => Promise<void>,
 *     cleanupRetired?: (ctx: { transactionId: string, direction: 'previous' | 'target', slot: any, password?: string, newPassword?: string, currentPassword?: string, lease?: unknown }) => Promise<void>,
 *   }>,
 *   durableControl?: {
 *     enterGate: (ctx: { transactionId: string, ownerId: string, epoch: number, protocolVersion: number, participants: string[] }) => Promise<{ lease?: unknown, epoch?: number, slots?: Record<string, any> } | void>,
 *     persistPrepared: (record: any) => Promise<void>,
 *     persistDecision: (record: any) => Promise<void>,
 *     persistFinalized: (record: any) => Promise<void>,
 *     persistRollbackFailed: (record: any) => Promise<void>,
 *     confirmCleanupParticipants?: (record: any, completedParticipants: string[]) => Promise<void>,
 *     reopenAfterFinalized: (record: any, completedParticipants?: string[]) => Promise<void>,
 *     verifyPreGateBlocked?: () => void,
 *   },
 *   onPhase?: (phase: string, detail?: Record<string, unknown>) => void,
 *   faultInjector?: {
 *     afterGate?: () => Promise<void> | void,
 *     beforePrepared?: () => Promise<void> | void,
 *     afterPrepared?: () => Promise<void> | void,
 *     beforeDecision?: () => Promise<void> | void,
 *     afterDecision?: () => Promise<void> | void,
 *     beforeFinalized?: () => Promise<void> | void,
 *     afterFinalized?: () => Promise<void> | void,
 *     beforeCleanup?: () => Promise<void> | void,
 *   },
 * }} options
 */
export async function changeMasterPasswordTransaction(options) {
  if (!options || typeof options !== 'object') {
    throw rotationError('INVALID_ROTATION_OPTIONS', 'Rotation options are required')
  }
  if (!Array.isArray(options.participants) || options.participants.length === 0) {
    return runLegacyReencryptTransaction({
      currentPassword: options.currentPassword,
      newPassword: options.newPassword,
      reencryptors: options.reencryptors || [],
      commit: options.commit || (() => ({})),
    })
  }

  const {
    currentPassword,
    newPassword,
    participants,
    durableControl,
    onPhase,
    faultInjector = {},
  } = options

  if (typeof currentPassword !== 'string' || !currentPassword || typeof newPassword !== 'string' || !newPassword) {
    throw rotationError('INVALID_PASSWORD_INPUT', 'Current and new master passwords are required')
  }
  if (!durableControl) {
    throw rotationError('ROTATION_DURABLE_CONTROL_REQUIRED', 'Durable control adapter is required for dual-slot rotation')
  }

  const seenIds = new Set()
  /** @type {string[]} */
  const participantIds = []
  for (const participant of participants) {
    if (!participant?.id || seenIds.has(participant.id)) {
      throw rotationError('INVALID_ROTATION_PARTICIPANT', `Duplicate or missing participant id: ${participant?.id || ''}`)
    }
    seenIds.add(participant.id)
    participantIds.push(participant.id)
  }

  const protocolVersion = options.protocolVersion ?? MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION
  const transactionId = options.transactionId || `rot-${Date.now()}-${Math.random().toString(16).slice(2, 10)}`
  const ownerId = options.ownerId || 'ui-password-rotation'
  let epoch = Number.isInteger(options.epoch) && /** @type {number} */ (options.epoch) > 0
    ? /** @type {number} */ (options.epoch)
    : 1

  const emit = (/** @type {string} */ phase, /** @type {Record<string, unknown>} */ detail = {}) => {
    try { onPhase?.(phase, detail) } catch {}
  }

  /** @type {Record<string, any>} */
  const slots = {}
  /** @type {Array<typeof participants[number]>} */
  const preparedOrder = []
  /** @type {unknown} */
  let gateLease = null
  let gateEntered = false
  let decisionDurable = false
  let preparedDigest = ''

  /** @param {string} state @param {string} decisionDirection @param {Record<string, unknown>} [extra] */
  const buildRecord = (state, decisionDirection, extra = {}) => ({
    protocolVersion,
    scope: NATIVE_ROTATION_TX_SCOPE,
    transactionId,
    ownerId,
    epoch,
    state,
    decisionDirection,
    participants: [...participantIds],
    slots: Object.fromEntries(Object.entries(slots).map(([k, v]) => [k, { ...v }])),
    preparedDigest,
    updatedAtMs: Date.now(),
    ...extra,
  })

  try {
    // 1. GATE: stop new ordinary writes and drain in-flight writers.
    emit(ROTATION_TX_STATE.GATE, { transactionId })
    const gateInfo = await durableControl.enterGate({
      transactionId,
      ownerId,
      epoch,
      protocolVersion,
      participants: [...participantIds],
    })
    gateEntered = true
    if (gateInfo && typeof gateInfo === 'object') {
      if ('lease' in gateInfo) gateLease = gateInfo.lease
      if (typeof gateInfo.epoch === 'number' && gateInfo.epoch > 0) epoch = gateInfo.epoch
      if (gateInfo.slots && typeof gateInfo.slots === 'object') {
        Object.assign(slots, gateInfo.slots)
      }
    }
    await faultInjector.afterGate?.()

    // 2. PREPARE all participants into isolated target slots with independent readback verification.
    for (const participant of participants) {
      preparedOrder.push(participant)
      const slot = await participant.prepare({
        transactionId,
        ownerId,
        epoch,
        currentPassword,
        newPassword,
        lease: gateLease,
        slots: { ...slots },
      })
      if (!slot || slot.participantId !== participant.id || !slot.targetSlot || !slot.targetDigest) {
        throw rotationError('ROTATION_SLOT_INVALID', `Participant ${participant.id} returned invalid slot metadata`)
      }
      slots[participant.id] = {
        participantId: slot.participantId,
        previousSlot: slot.previousSlot || '',
        targetSlot: slot.targetSlot,
        previousDigest: slot.previousDigest || '',
        targetDigest: slot.targetDigest,
        metadata: slot.metadata ? { ...slot.metadata } : {},
      }
      if (typeof participant.verifyTarget === 'function') {
        await participant.verifyTarget({
          transactionId,
          newPassword,
          slot: slots[participant.id],
          lease: gateLease,
        })
      }
    }

    // 3. Persist PREPARED with immutable preparedDigest.
    await faultInjector.beforePrepared?.()
    preparedDigest = computeRotationPreparedDigest({
      transactionId,
      ownerId,
      epoch,
      protocolVersion,
      participants: participantIds,
      slots,
    })
    const preparedRecord = buildRecord(ROTATION_TX_STATE.PREPARED, '')
    await durableControl.persistPrepared(preparedRecord)
    emit(ROTATION_TX_STATE.PREPARED, { transactionId, preparedDigest })
    await faultInjector.afterPrepared?.()

    // 4. Persist DECISION(target) — single irreversible linearization point.
    await faultInjector.beforeDecision?.()
    const recomputedDigest = computeRotationPreparedDigest({
      transactionId,
      ownerId,
      epoch,
      protocolVersion,
      participants: participantIds,
      slots,
    })
    if (recomputedDigest !== preparedDigest) {
      throw rotationError('PREPARED_DIGEST_IMMUTABLE_VIOLATION', 'Prepared slot binding mutated before DECISION')
    }
    const decisionRecord = buildRecord(ROTATION_TX_STATE.DECISION, 'target')
    await durableControl.persistDecision(decisionRecord)
    decisionDurable = true
    emit(ROTATION_TX_STATE.DECISION, { transactionId, direction: 'target', preparedDigest })
    await faultInjector.afterDecision?.()
  } catch (error) {
    if (decisionDurable || (error && typeof error === 'object' && /** @type {any} */ (error).postDecision === true)) {
      // Strictly forbidden to rollback after DECISION(target) or ambiguous post-decision commit!
      // Stay Fail-Closed; cold-start or explicit recovery converges forward to target.
      if (error && typeof error === 'object') {
        /** @type {any} */ (error).postDecision = true
      }
      throw error
    }

    if (gateEntered) {
      // Pre-DECISION failure: compensate prepared participants in strict reverse order.
      let rollbackFailed = false
      /** @type {Array<{ participantId: string, message: string }>} */
      const rollbackErrors = []
      for (const participant of [...preparedOrder].reverse()) {
        try {
          await participant.rollbackPrepared({
            transactionId,
            currentPassword,
            slot: slots[participant.id] || null,
            lease: gateLease,
          })
        } catch (rollbackErr) {
          rollbackFailed = true
          rollbackErrors.push({
            participantId: participant.id,
            message: rollbackErr instanceof Error ? rollbackErr.message : String(rollbackErr),
          })
        }
      }

      if (rollbackFailed) {
        const failedRecord = buildRecord(ROTATION_TX_STATE.ROLLBACK_FAILED, 'previous', {
          rollbackFailed: true,
          rollbackErrors,
        })
        try {
          await durableControl.persistRollbackFailed(failedRecord)
        } catch {
          // Keep blocked in memory even if secondary persistence fails.
        }
        if (error && typeof error === 'object') {
          Object.assign(error, { rollbackFailed: true, rollbackErrors })
        }
        throw error
      }

      // Compensation succeeded and previous slots verified readable -> converge DECISION(previous) -> FINALIZED -> OPEN.
      try {
        const abortPreparedDigest = preparedDigest || computeRotationPreparedDigest({
          transactionId,
          ownerId,
          epoch,
          protocolVersion,
          participants: participantIds,
          slots: Object.fromEntries(
            participantIds.map(id => [id, slots[id] || {
              participantId: id,
              previousSlot: '',
              targetSlot: '',
              previousDigest: '',
              targetDigest: 'aborted-before-prepare',
              metadata: {},
            }]),
          ),
        })
        preparedDigest = abortPreparedDigest
        const prevDecisionRecord = buildRecord(ROTATION_TX_STATE.DECISION, 'previous', { abortOnly: true })
        await durableControl.persistDecision(prevDecisionRecord)
        const prevFinalizedRecord = buildRecord(ROTATION_TX_STATE.FINALIZED, 'previous', { abortOnly: true })
        await durableControl.persistFinalized(prevFinalizedRecord)
        /** @type {Array<{ participantId: string, message: string }>} */
        const abortCleanupErrors = []
        /** @type {string[]} */
        const abortCompletedCleanupIds = []
        for (const participant of [...preparedOrder].reverse()) {
          if (typeof participant.cleanupRetired === 'function') {
            try {
              await participant.cleanupRetired({
                transactionId,
                direction: 'previous',
                slot: slots[participant.id] || null,
                password: currentPassword,
                currentPassword,
                lease: gateLease,
              })
              abortCompletedCleanupIds.push(participant.id)
            } catch (cleanupErr) {
              abortCleanupErrors.push({
                participantId: participant.id,
                message: cleanupErr instanceof Error ? cleanupErr.message : String(cleanupErr),
              })
            }
          } else if (participant.id) {
            abortCompletedCleanupIds.push(participant.id)
          }
        }
        // Any participant that never entered prepare() had no staged target artifacts created;
        // if pre-prepare invariants hold, include it in completed cleanup confirmation on abort.
        for (const id of participantIds) {
          if (!preparedOrder.some(p => p.id === id) && id !== 'kanata-sqlite' && !abortCompletedCleanupIds.includes(id)) {
            abortCompletedCleanupIds.push(id)
          }
        }
        if (abortCleanupErrors.length > 0) {
          await durableControl.confirmCleanupParticipants?.(prevFinalizedRecord, abortCompletedCleanupIds).catch(() => {})
          await durableControl.persistFinalized({
            ...prevFinalizedRecord,
            cleanupPending: true,
            cleanupErrors: abortCleanupErrors,
            updatedAtMs: Date.now(),
          }).catch(() => {})
        } else {
          await durableControl.reopenAfterFinalized(prevFinalizedRecord, abortCompletedCleanupIds)
        }
      } catch (abortErr) {
        const failedRecord = buildRecord(ROTATION_TX_STATE.ROLLBACK_FAILED, 'previous', {
          rollbackFailed: true,
          rollbackErrors: [{ participantId: 'coordinator', message: abortErr instanceof Error ? abortErr.message : String(abortErr) }],
        })
        await durableControl.persistRollbackFailed(failedRecord).catch(() => {})
        if (error && typeof error === 'object') {
          /** @type {any} */ (error).rollbackFailed = true
        }
      }
    }
    throw error
  }

  // 5. Post-DECISION(target): forward-only convergence! Never roll back to previous.
  /** @type {Record<string, any>} */
  const commitResults = {}
  const finalizedRecord = buildRecord(ROTATION_TX_STATE.FINALIZED, 'target')
  try {
    for (const participant of participants) {
      commitResults[participant.id] = await participant.commitTarget({
        transactionId,
        newPassword,
        slot: slots[participant.id],
        lease: gateLease,
      })
    }
    for (const participant of participants) {
      if (typeof participant.verifyActiveTarget === 'function') {
        await participant.verifyActiveTarget({
          transactionId,
          newPassword,
          slot: slots[participant.id],
          lease: gateLease,
        })
      }
    }

    await faultInjector.beforeFinalized?.()
    await durableControl.persistFinalized(finalizedRecord)
    emit(ROTATION_TX_STATE.FINALIZED, { transactionId, direction: 'target', preparedDigest })
    await faultInjector.afterFinalized?.()
  } catch (postDecisionErr) {
    if (postDecisionErr && typeof postDecisionErr === 'object') {
      Object.assign(postDecisionErr, { postDecision: true })
    }
    throw postDecisionErr
  }

  // 6. CLEANUP: only allowed AFTER FINALIZED is persisted & readback-verified.
  // Cleanup failures never roll back FINALIZED, retain durable recovery-blocked FINALIZED state,
  // and throw so callers never receive false clean completion.
  await faultInjector.beforeCleanup?.()
  emit(ROTATION_TX_STATE.CLEANUP, { transactionId })
  /** @type {Array<{ participantId: string, message: string }>} */
  const cleanupErrors = []
  /** @type {string[]} */
  const completedCleanupIds = []
  for (const participant of participants) {
    if (typeof participant.cleanupRetired === 'function') {
      try {
        await participant.cleanupRetired({
          transactionId,
          direction: 'target',
          slot: slots[participant.id],
          password: newPassword,
          newPassword,
          lease: gateLease,
        })
        completedCleanupIds.push(participant.id)
      } catch (cleanupErr) {
        cleanupErrors.push({
          participantId: participant.id,
          message: cleanupErr instanceof Error ? cleanupErr.message : String(cleanupErr),
        })
      }
    } else if (participant.id) {
      completedCleanupIds.push(participant.id)
    }
  }

  if (cleanupErrors.length > 0) {
    await durableControl.confirmCleanupParticipants?.(finalizedRecord, completedCleanupIds).catch(() => {})
    await durableControl.persistFinalized({
      ...finalizedRecord,
      cleanupPending: true,
      cleanupErrors,
      updatedAtMs: Date.now(),
    }).catch(() => {})
    throw rotationError('ROTATION_CLEANUP_FAILED', 'Rotation cleanup failed', {
      transactionId,
      direction: 'target',
      finalized: true,
      postDecision: true,
      cleanupErrors,
    })
  }

  // 7. Reopen ordinary writer admission only after FINALIZED route & cleanup verification.
  await durableControl.reopenAfterFinalized(finalizedRecord, completedCleanupIds)
  emit(ROTATION_TX_STATE.OPEN, { transactionId })

  const authResult = commitResults.auth && typeof commitResults.auth === 'object' ? commitResults.auth : {}
  return {
    transactionId,
    preparedDigest,
    direction: 'target',
    finalized: true,
    participants: [...participantIds],
    slots,
    cleanupErrors,
    biometricAttempted: Boolean(authResult.biometricAttempted),
    biometricReady: Boolean(authResult.biometricReady),
    commitResults,
  }
}

/**
 * Cold-start & explicit idempotent recovery for an interrupted dual-slot rotation transaction.
 * - ROLLBACK_FAILED -> stays strictly blocked, never auto-clears or deletes materials.
 * - GATE / PREPARED -> converges ONLY to previous (requires currentPassword), never promotes target.
 * - DECISION(target) -> converges ONLY to target (requires newPassword), never rolls back to previous.
 * - DECISION(previous) -> converges ONLY to previous (requires currentPassword).
 * - FINALIZED -> idempotent cleanup + verify & reopen.
 *
 * @param {{
 *   record: any,
 *   password: string,
 *   participants: Array<{
 *     id: string,
 *     commitTarget: (ctx: { transactionId: string, newPassword: string, slot: any, lease?: unknown }) => Promise<any>,
 *     verifyActiveTarget?: (ctx: { transactionId: string, newPassword: string, slot: any, lease?: unknown }) => Promise<void>,
 *     rollbackPrepared: (ctx: { transactionId: string, currentPassword: string, slot: any, lease?: unknown }) => Promise<void>,
 *     cleanupRetired?: (ctx: { transactionId: string, direction: 'previous' | 'target', slot: any, password?: string, newPassword?: string, currentPassword?: string, lease?: unknown }) => Promise<void>,
 *   }>,
 *   durableControl: {
 *     persistDecision: (record: any) => Promise<void>,
 *     persistFinalized: (record: any) => Promise<void>,
 *     persistRollbackFailed: (record: any) => Promise<void>,
 *     confirmCleanupParticipants?: (record: any, completedParticipants: string[]) => Promise<void>,
 *     reopenAfterFinalized: (record: any, completedParticipants?: string[]) => Promise<void>,
 *   },
 *   lease?: unknown,
 * }} options
 */
export async function recoverMasterPasswordRotation({
  record,
  password,
  participants,
  durableControl,
  lease = null,
}) {
  if (!record || typeof record !== 'object') {
    return { recovered: true, direction: 'none', alreadyClean: true, cleanupErrors: [] }
  }
  if (record.protocolVersion !== MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION) {
    throw rotationError('UNSUPPORTED_ROTATION_PROTOCOL_VERSION', `Unsupported rotation protocol version: ${record.protocolVersion}`)
  }
  if (record.state === ROTATION_TX_STATE.ROLLBACK_FAILED || record.rollbackFailed === true) {
    throw rotationError('ROTATION_ROLLBACK_FAILED_BLOCKED', 'Previous rotation rollback failed; manual preservation required', {
      rollbackFailed: true,
    })
  }
  if (typeof password !== 'string' || !password) {
    throw rotationError('INVALID_PASSWORD_INPUT', 'Recovery password is required')
  }

  const participantMap = new Map(participants.map(p => [p.id, p]))
  /** @type {string[]} */
  const orderedIds = Array.isArray(record.participants) && record.participants.length > 0
    ? record.participants
    : participants.map(p => p.id)
  const orderedParticipants = orderedIds.map(id => {
    const found = participantMap.get(id)
    if (!found) throw rotationError('MISSING_ROTATION_PARTICIPANT', `Unknown participant in rotation record: ${id}`)
    return found
  })

  if (record.state === ROTATION_TX_STATE.FINALIZED) {
    const direction = record.decisionDirection === 'target' ? 'target' : 'previous'
    /** @type {Array<{ participantId: string, message: string }>} */
    const cleanupErrors = []
    /** @type {string[]} */
    const completedCleanupIds = []
    for (const participant of orderedParticipants) {
      if (typeof participant.cleanupRetired === 'function') {
        try {
          await participant.cleanupRetired({
            transactionId: record.transactionId,
            direction,
            slot: record.slots?.[participant.id] || null,
            password,
            ...(direction === 'target' ? { newPassword: password } : { currentPassword: password }),
            lease,
          })
          completedCleanupIds.push(participant.id)
        } catch (err) {
          cleanupErrors.push({
            participantId: participant.id,
            message: err instanceof Error ? err.message : String(err),
          })
        }
      } else if (participant.id) {
        completedCleanupIds.push(participant.id)
      }
    }
    if (cleanupErrors.length > 0) {
      await durableControl.confirmCleanupParticipants?.(record, completedCleanupIds).catch(() => {})
      await durableControl.persistFinalized({
        ...record,
        state: ROTATION_TX_STATE.FINALIZED,
        decisionDirection: direction,
        cleanupPending: true,
        cleanupErrors,
        updatedAtMs: Date.now(),
      }).catch(() => {})
      throw rotationError('ROTATION_CLEANUP_FAILED', 'Recovery cleanup failed', {
        transactionId: record.transactionId,
        direction,
        finalized: true,
        recovered: false,
        cleanupErrors,
      })
    }
    await durableControl.reopenAfterFinalized(record, completedCleanupIds)
    return { recovered: true, direction, alreadyFinalized: true, cleanupErrors }
  }

  if (record.state === ROTATION_TX_STATE.DECISION && record.decisionDirection === 'target') {
    // Re-verify immutable preparedDigest before irreversible forward convergence to target.
    if (typeof record.preparedDigest !== 'string' || !record.preparedDigest || !record.slots || typeof record.slots !== 'object') {
      throw rotationError('PREPARED_DIGEST_MISSING', 'Missing preparedDigest or slots on DECISION(target) rotation record')
    }
    const recomputedDigest = computeRotationPreparedDigest({
      transactionId: record.transactionId,
      ownerId: record.ownerId,
      epoch: record.epoch,
      protocolVersion: record.protocolVersion,
      participants: orderedIds,
      slots: record.slots,
    })
    if (recomputedDigest !== record.preparedDigest) {
      throw rotationError('PREPARED_DIGEST_MISMATCH', 'DECISION(target) rotation record preparedDigest verification failed')
    }
    // Irreversible forward-only convergence to target!
    for (const participant of orderedParticipants) {
      await participant.commitTarget({
        transactionId: record.transactionId,
        newPassword: password,
        slot: record.slots?.[participant.id] || null,
        lease,
      })
    }
    for (const participant of orderedParticipants) {
      if (typeof participant.verifyActiveTarget === 'function') {
        await participant.verifyActiveTarget({
          transactionId: record.transactionId,
          newPassword: password,
          slot: record.slots?.[participant.id] || null,
          lease,
        })
      }
    }
    const finalizedRecord = {
      ...record,
      state: ROTATION_TX_STATE.FINALIZED,
      decisionDirection: 'target',
      updatedAtMs: Date.now(),
    }
    await durableControl.persistFinalized(finalizedRecord)

    /** @type {Array<{ participantId: string, message: string }>} */
    const cleanupErrors = []
    /** @type {string[]} */
    const completedCleanupIds = []
    for (const participant of orderedParticipants) {
      if (typeof participant.cleanupRetired === 'function') {
        try {
          await participant.cleanupRetired({
            transactionId: record.transactionId,
            direction: 'target',
            slot: record.slots?.[participant.id] || null,
            password,
            newPassword: password,
            lease,
          })
          completedCleanupIds.push(participant.id)
        } catch (err) {
          cleanupErrors.push({
            participantId: participant.id,
            message: err instanceof Error ? err.message : String(err),
          })
        }
      } else if (participant.id) {
        completedCleanupIds.push(participant.id)
      }
    }
    if (cleanupErrors.length > 0) {
      await durableControl.confirmCleanupParticipants?.(finalizedRecord, completedCleanupIds).catch(() => {})
      await durableControl.persistFinalized({
        ...finalizedRecord,
        cleanupPending: true,
        cleanupErrors,
        updatedAtMs: Date.now(),
      }).catch(() => {})
      throw rotationError('ROTATION_CLEANUP_FAILED', 'Recovery cleanup failed', {
        transactionId: record.transactionId,
        direction: 'target',
        finalized: true,
        recovered: false,
        cleanupErrors,
      })
    }
    await durableControl.reopenAfterFinalized(finalizedRecord, completedCleanupIds)
    return { recovered: true, direction: 'target', alreadyFinalized: false, cleanupErrors }
  }

  if (
    record.state === ROTATION_TX_STATE.GATE
    || record.state === ROTATION_TX_STATE.PREPARED
    || (record.state === ROTATION_TX_STATE.DECISION && record.decisionDirection === 'previous')
  ) {
    // Undecided GATE/PREPARED or DECISION(previous) -> converge ONLY to previous in reverse order!
    if (record.state !== ROTATION_TX_STATE.DECISION) {
      await durableControl.persistDecision({
        ...record,
        state: ROTATION_TX_STATE.DECISION,
        decisionDirection: 'previous',
        abortOnly: true,
        updatedAtMs: Date.now(),
      })
    }
    let rollbackFailed = false
    /** @type {Array<{ participantId: string, message: string }>} */
    const rollbackErrors = []
    for (const participant of [...orderedParticipants].reverse()) {
      try {
        await participant.rollbackPrepared({
          transactionId: record.transactionId,
          currentPassword: password,
          slot: record.slots?.[participant.id] || null,
          lease,
        })
      } catch (err) {
        rollbackFailed = true
        rollbackErrors.push({
          participantId: participant.id,
          message: err instanceof Error ? err.message : String(err),
        })
      }
    }
    if (rollbackFailed) {
      const failedRecord = {
        ...record,
        state: ROTATION_TX_STATE.ROLLBACK_FAILED,
        decisionDirection: 'previous',
        rollbackFailed: true,
        rollbackErrors,
        updatedAtMs: Date.now(),
      }
      await durableControl.persistRollbackFailed(failedRecord).catch(() => {})
      throw rotationError('ROTATION_ROLLBACK_FAILED', 'Recovery rollback to previous failed', {
        rollbackFailed: true,
        rollbackErrors,
      })
    }
    const finalizedRecord = {
      ...record,
      state: ROTATION_TX_STATE.FINALIZED,
      decisionDirection: 'previous',
      abortOnly: true,
      updatedAtMs: Date.now(),
    }
    await durableControl.persistFinalized(finalizedRecord)

    /** @type {Array<{ participantId: string, message: string }>} */
    const cleanupErrors = []
    /** @type {string[]} */
    const completedCleanupIds = []
    for (const participant of [...orderedParticipants].reverse()) {
      if (typeof participant.cleanupRetired === 'function') {
        try {
          await participant.cleanupRetired({
            transactionId: record.transactionId,
            direction: 'previous',
            slot: record.slots?.[participant.id] || null,
            password,
            currentPassword: password,
            lease,
          })
          completedCleanupIds.push(participant.id)
        } catch (err) {
          cleanupErrors.push({
            participantId: participant.id,
            message: err instanceof Error ? err.message : String(err),
          })
        }
      } else if (participant.id) {
        completedCleanupIds.push(participant.id)
      }
    }
    if (cleanupErrors.length > 0) {
      await durableControl.confirmCleanupParticipants?.(finalizedRecord, completedCleanupIds).catch(() => {})
      await durableControl.persistFinalized({
        ...finalizedRecord,
        cleanupPending: true,
        cleanupErrors,
        updatedAtMs: Date.now(),
      }).catch(() => {})
      throw rotationError('ROTATION_CLEANUP_FAILED', 'Recovery cleanup failed', {
        transactionId: record.transactionId,
        direction: 'previous',
        finalized: true,
        recovered: false,
        cleanupErrors,
      })
    }
    await durableControl.reopenAfterFinalized(finalizedRecord, completedCleanupIds)
    return { recovered: true, direction: 'previous', alreadyFinalized: false, cleanupErrors }
  }

  throw rotationError('UNKNOWN_ROTATION_STATE', `Unknown rotation state: ${record.state}`)
}
