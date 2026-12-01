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

/**
 * Reconcile the JS rotation journal with the authenticated Native control-head snapshot.
 * Native DECISION is the cross-layer irreversible authority. A missing, stale, or conflicting
 * JS journal must never cause a rollback across Native DECISION(target).
 *
 * @param {any | null} record
 * @param {any} nativeProbe Result of KanataM6RestoreBridge.probeState().
 */
export function reconcileNativeRotationControlRecord(record, nativeProbe) {
  const head = nativeProbe?.headRecord
  const pendingJs = Boolean(record && record.state && record.state !== ROTATION_TX_STATE.OPEN)
  if (!nativeProbe || nativeProbe.initialized === false) {
    if (pendingJs) throw rotationError('NATIVE_ROTATION_STATE_UNVERIFIABLE', 'Native rotation authority is unavailable')
    return { isRotation: false, record, direction: '', nativeState: '' }
  }
  if (!head || head.kind !== 'kanata-master-password-rotation') {
    if (pendingJs) throw rotationError('NATIVE_ROTATION_STATE_MISSING', 'JS rotation journal has no matching authenticated Native rotation head')
    return { isRotation: false, record, direction: '', nativeState: '' }
  }

  const state = head.state
  if (!record || record.state === ROTATION_TX_STATE.OPEN) {
    if (state === ROTATION_TX_STATE.GATE) {
      return { isRotation: true, record: null, direction: 'previous', nativeState: state, nativeRecord: head, nativeOnly: true }
    }
    if (state === ROTATION_TX_STATE.FINALIZED && !nativeProbe.blocked) {
      return { isRotation: false, record: null, direction: head.decisionDirection || '', nativeState: state, nativeRecord: head }
    }
    throw rotationError('ROTATION_JS_CONTROL_MISSING', 'Native rotation advanced beyond GATE but its JS participant journal is missing')
  }

  if (head.txnId !== record.transactionId
    || head.ownerId !== record.ownerId
    || Number(head.epoch) !== Number(record.epoch)) {
    throw rotationError('ROTATION_AUTHORITY_IDENTITY_MISMATCH', 'Native and JS rotation transaction identity, owner, or epoch differ')
  }
  if (!Array.isArray(head.participants)
    || !Array.isArray(record.participants)
    || head.participants.length !== record.participants.length
    || head.participants.some((id, index) => id !== record.participants[index])) {
    throw rotationError('ROTATION_AUTHORITY_PARTICIPANT_MISMATCH', 'Native and JS rotation participant order differs')
  }
  if (!/^[a-f0-9]{64}$/.test(String(head.recordDigest || ''))) {
    throw rotationError('ROTATION_AUTHORITY_RECORD_INVALID', 'Native rotation head record digest is invalid')
  }

  if (state === ROTATION_TX_STATE.GATE || state === ROTATION_TX_STATE.PREPARED) {
    if (record.state === ROTATION_TX_STATE.DECISION && record.decisionDirection === 'target') {
      throw rotationError('ROTATION_AUTHORITY_DECISION_CONFLICT', 'JS claims DECISION(target) while Native has not committed that decision')
    }
    if (record.state === ROTATION_TX_STATE.FINALIZED && record.decisionDirection === 'target') {
      throw rotationError('ROTATION_AUTHORITY_FINALIZED_CONFLICT', 'JS claims target finalization while Native remains undecided')
    }
    return { isRotation: true, record, direction: 'previous', nativeState: state, nativeRecord: head }
  }

  if (state === ROTATION_TX_STATE.DECISION || state === ROTATION_TX_STATE.FINALIZED) {
    const direction = head.decisionDirection
    if (direction !== 'target' && direction !== 'previous') {
      throw rotationError('ROTATION_AUTHORITY_DIRECTION_INVALID', 'Native rotation decision direction is invalid')
    }
    if (record.state === ROTATION_TX_STATE.GATE && direction === 'target') {
      throw rotationError('ROTATION_AUTHORITY_DECISION_CONFLICT', 'Native target decision has no matching JS PREPARED participant journal')
    }
    if (record.decisionDirection && record.decisionDirection !== direction) {
      throw rotationError('ROTATION_AUTHORITY_DECISION_CONFLICT', 'Native and JS irreversible rotation directions differ')
    }
    if (!record.slots || typeof record.slots !== 'object' || !record.preparedDigest) {
      throw rotationError('ROTATION_JS_PREPARED_BINDING_MISSING', 'JS participant slots or preparedDigest are missing')
    }
    const computed = computeRotationPreparedDigest({
      transactionId: record.transactionId,
      ownerId: record.ownerId,
      epoch: record.epoch,
      protocolVersion: record.protocolVersion,
      participants: record.participants,
      slots: record.slots,
    })
    if (computed !== record.preparedDigest) {
      throw rotationError('PREPARED_DIGEST_MISMATCH', 'JS participant preparedDigest failed reconciliation')
    }
    if (!/^[a-f0-9]{64}$/.test(String(head.inputDigest || ''))) {
      throw rotationError('ROTATION_AUTHORITY_INPUT_DIGEST_INVALID', 'Native rotation inputDigest is invalid')
    }
    // Normalize to DECISION so recovery replays all JS participants idempotently, even when
    // Native has already reached FINALIZED but the JS journal write/callback was lost.
    const reconciled = {
      ...record,
      state: ROTATION_TX_STATE.DECISION,
      decisionDirection: direction,
      updatedAtMs: Date.now(),
    }
    return { isRotation: true, record: reconciled, direction, nativeState: state, nativeRecord: head, reconciled: true }
  }

  throw rotationError('ROTATION_AUTHORITY_STATE_INVALID', `Unknown Native rotation state: ${state}`)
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
 *     prepare: (ctx: { transactionId: string, ownerId: string, epoch: number, currentPassword: string, newPassword: string, lease?: unknown }) => Promise<{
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
 *     cleanupRetired?: (ctx: { transactionId: string, direction: 'previous' | 'target', slot: any, lease?: unknown }) => Promise<void>,
 *   }>,
 *   durableControl?: {
 *     enterGate: (ctx: { transactionId: string, ownerId: string, epoch: number, protocolVersion: number, participants: string[] }) => Promise<{ lease?: unknown, epoch?: number } | void>,
 *     persistPrepared: (record: any) => Promise<void>,
 *     persistDecision: (record: any) => Promise<void>,
 *     persistFinalized: (record: any) => Promise<void>,
 *     persistRollbackFailed: (record: any) => Promise<void>,
 *     reopenAfterFinalized: (record: any) => Promise<void>,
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
        for (const participant of [...preparedOrder].reverse()) {
          if (typeof participant.cleanupRetired === 'function') {
            await participant.cleanupRetired({
              transactionId,
              direction: 'previous',
              slot: slots[participant.id] || null,
              lease: gateLease,
            }).catch(() => {})
          }
        }
        await durableControl.reopenAfterFinalized(prevFinalizedRecord)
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
  // Cleanup failures are recorded independently and never roll back FINALIZED.
  await faultInjector.beforeCleanup?.()
  emit(ROTATION_TX_STATE.CLEANUP, { transactionId })
  /** @type {Array<{ participantId: string, message: string }>} */
  const cleanupErrors = []
  for (const participant of participants) {
    if (typeof participant.cleanupRetired === 'function') {
      try {
        await participant.cleanupRetired({
          transactionId,
          direction: 'target',
          slot: slots[participant.id],
          lease: gateLease,
        })
      } catch (cleanupErr) {
        cleanupErrors.push({
          participantId: participant.id,
          message: cleanupErr instanceof Error ? cleanupErr.message : String(cleanupErr),
        })
      }
    }
  }

  // 7. Reopen ordinary writer admission only after FINALIZED route verification.
  await durableControl.reopenAfterFinalized(finalizedRecord)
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
 *     cleanupRetired?: (ctx: { transactionId: string, direction: 'previous' | 'target', slot: any, lease?: unknown }) => Promise<void>,
 *   }>,
 *   durableControl: {
 *     persistDecision: (record: any) => Promise<void>,
 *     persistFinalized: (record: any) => Promise<void>,
 *     persistRollbackFailed: (record: any) => Promise<void>,
 *     reopenAfterFinalized: (record: any) => Promise<void>,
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
    for (const participant of orderedParticipants) {
      if (typeof participant.cleanupRetired === 'function') {
        try {
          await participant.cleanupRetired({
            transactionId: record.transactionId,
            direction,
            slot: record.slots?.[participant.id] || null,
            lease,
          })
        } catch (err) {
          cleanupErrors.push({
            participantId: participant.id,
            message: err instanceof Error ? err.message : String(err),
          })
        }
      }
    }
    await durableControl.reopenAfterFinalized(record)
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
    for (const participant of orderedParticipants) {
      if (typeof participant.cleanupRetired === 'function') {
        try {
          await participant.cleanupRetired({
            transactionId: record.transactionId,
            direction: 'target',
            slot: record.slots?.[participant.id] || null,
            lease,
          })
        } catch (err) {
          cleanupErrors.push({
            participantId: participant.id,
            message: err instanceof Error ? err.message : String(err),
          })
        }
      }
    }
    await durableControl.reopenAfterFinalized(finalizedRecord)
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
    for (const participant of [...orderedParticipants].reverse()) {
      if (typeof participant.cleanupRetired === 'function') {
        try {
          await participant.cleanupRetired({
            transactionId: record.transactionId,
            direction: 'previous',
            slot: record.slots?.[participant.id] || null,
            lease,
          })
        } catch (err) {
          cleanupErrors.push({
            participantId: participant.id,
            message: err instanceof Error ? err.message : String(err),
          })
        }
      }
    }
    await durableControl.reopenAfterFinalized(finalizedRecord)
    return { recovered: true, direction: 'previous', alreadyFinalized: false, cleanupErrors }
  }

  throw rotationError('UNKNOWN_ROTATION_STATE', `Unknown rotation state: ${record.state}`)
}
