// @ts-check
// M6-04 Cross-business Master Password & Local KEK Rotation Coordinator.
//
// Coordinates:
// - Unified JS Writer Admission (OPEN -> CLOSING -> CLOSED -> OPEN) + restoreState.blocked
// - All registered protectedModules participants (passwords, chat + historical archive pages)
// - Auth verifier dual-slot + safe biometric credential refresh
// - Optional isolated synthetic Native SQLite same-DEK KEK rewrap & Native recovery verifier
//   via KanataM6RestoreBridge (ONLY when genuinely registered in com.yubin.formyself.m2qa).
// - Cold-start probe & idempotent recovery across process death / SIGKILL.

import { Capacitor, registerPlugin } from '@capacitor/core'
import { STORAGE_KEYS } from '../platform/storage/keys.js'
import { preferenceStorage as defaultPreferenceStorage } from '../platform/storage/preferences.js'
import { restoreState as defaultRestoreState } from '../platform/storage/restoreState.js'
import { writerAdmission as defaultWriterAdmission } from '../platform/storage/writerAdmission.js'
import {
  MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
  ROTATION_TX_STATE,
  changeMasterPasswordTransaction,
  recoverMasterPasswordRotation,
  reconcileNativeRotationControlRecord,
} from '../services/masterPasswordChange.js'

/** @type {any} */
let cachedBridge = null
const getNativeBridge = () => {
  if (!cachedBridge) cachedBridge = registerPlugin('KanataM6RestoreBridge')
  return cachedBridge
}

/** @param {typeof Capacitor} [capacitor] */
export function isNativeRotationBridgeAvailable(capacitor = Capacitor) {
  return capacitor?.getPlatform?.() === 'android'
    && Boolean(capacitor?.isPluginAvailable?.('KanataM6RestoreBridge'))
}

/**
 * Normalize and validate a persisted JS rotation control record.
 * Never allows unknown protocol versions or malformed shapes to silently pass as clean.
 * @param {string | null} raw
 */
export function parseRotationControlRecord(raw) {
  if (raw === null || raw === undefined || raw === '') return null
  if (typeof raw !== 'string') {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  let parsed
  try {
    parsed = JSON.parse(raw)
  } catch {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  if (parsed.protocolVersion !== MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION) {
    throw Object.assign(
      new Error(`UNSUPPORTED_ROTATION_PROTOCOL_VERSION:${parsed.protocolVersion}`),
      { code: 'UNSUPPORTED_ROTATION_PROTOCOL_VERSION' },
    )
  }
  const validStates = new Set(Object.values(ROTATION_TX_STATE))
  if (!validStates.has(parsed.state) || typeof parsed.transactionId !== 'string' || !parsed.transactionId) {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  if (typeof parsed.ownerId !== 'string' || !parsed.ownerId || !Number.isSafeInteger(parsed.epoch) || parsed.epoch < 0) {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  if (!Array.isArray(parsed.participants) || parsed.participants.some(id => typeof id !== 'string' || !id)) {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  if (parsed.slots !== undefined && (typeof parsed.slots !== 'object' || parsed.slots === null || Array.isArray(parsed.slots))) {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  if (parsed.decisionDirection !== undefined && !['', 'previous', 'target'].includes(parsed.decisionDirection)) {
    throw Object.assign(new Error('ROTATION_CONTROL_CORRUPT'), { code: 'ROTATION_CONTROL_CORRUPT' })
  }
  return parsed
}

/**
 * Read-only probe for any pending/interrupted/rollback-failed master password rotation transaction.
 * @param {{ preferences?: import('./contracts').PreferenceDriver }} [options]
 */
export async function probeMasterPasswordRotation({ preferences = defaultPreferenceStorage } = {}) {
  const stored = await preferences.get({ key: STORAGE_KEYS.masterPasswordRotationTx })
  if (!stored || stored.value === null || stored.value === undefined || stored.value === '') {
    return { pending: false, blocked: false, state: ROTATION_TX_STATE.OPEN, record: null }
  }
  const record = parseRotationControlRecord(stored.value)
  if (!record) {
    return { pending: false, blocked: false, state: ROTATION_TX_STATE.OPEN, record: null }
  }
  if (record.state === ROTATION_TX_STATE.OPEN) {
    return { pending: false, blocked: false, state: ROTATION_TX_STATE.OPEN, record }
  }
  return {
    pending: true,
    blocked: true,
    state: record.state,
    decisionDirection: record.decisionDirection || '',
    rollbackFailed: record.state === ROTATION_TX_STATE.ROLLBACK_FAILED || record.rollbackFailed === true,
    record,
  }
}

/**
 * Create an auth rotation participant adapter from an authStore instance.
 * @param {any} authStore
 * @param {number} [sessionRevision]
 */
export function createAuthRotationParticipant(authStore, sessionRevision) {
  return {
    id: 'auth',
    prepare: ctx => authStore.preparePasswordRotation(ctx),
    verifyTarget: ctx => authStore.verifyPasswordRotationTarget(ctx),
    commitTarget: ctx => authStore.commitPasswordRotation({
      ...ctx,
      revision: sessionRevision ?? authStore.sessionRevision,
    }),
    verifyActiveTarget: ctx => authStore.verifyActivePasswordRotationTarget(ctx),
    rollbackPrepared: ctx => authStore.rollbackPasswordRotation(ctx),
    cleanupRetired: ctx => authStore.cleanupPasswordRotation(ctx),
  }
}

/**
 * Create a durable master-password rotation coordinator wiring JS WriterAdmission,
 * persisted rotation control record, optional Native KanataM6RestoreBridge,
 * protectedModules participants, and Auth verifier.
 *
 * @param {{
 *   authStore: any,
 *   getProtectedParticipants: () => Promise<Array<any>>,
 *   preferences?: import('./contracts').PreferenceDriver,
 *   restoreState?: import('./contracts').RestoreState,
 *   writerAdmission?: import('./contracts').WriterAdmissionCoordinator,
 *   drainApplicationStores?: (drainToken: object) => Promise<unknown>,
 *   drainTimeoutMs?: number,
 *   ownerId?: string,
 *   capacitor?: typeof Capacitor,
 *   nativeBridge?: any,
 * }} options
 */
export function createMasterPasswordRotationCoordinator({
  authStore,
  getProtectedParticipants,
  preferences = defaultPreferenceStorage,
  restoreState = defaultRestoreState,
  writerAdmission = defaultWriterAdmission,
  drainApplicationStores,
  drainTimeoutMs = 15000,
  ownerId = 'ui-password-rotation',
  capacitor = Capacitor,
  nativeBridge = null,
}) {
  let inFlight = false
  let epochCounter = 0

  const resolveNativeBridge = () => {
    if (nativeBridge) return nativeBridge
    if (isNativeRotationBridgeAvailable(capacitor)) return getNativeBridge()
    return null
  }

  /** @param {any} record @param {unknown} txLease */
  const persistControlRecordVerified = async (record, txLease) => {
    const serialized = JSON.stringify(record)
    await preferences.set({ key: STORAGE_KEYS.masterPasswordRotationTx, value: serialized }, txLease)
    const readBack = await preferences.get({ key: STORAGE_KEYS.masterPasswordRotationTx })
    if (readBack.value !== serialized) {
      throw Object.assign(new Error('ROTATION_CONTROL_READBACK_MISMATCH'), { code: 'ROTATION_CONTROL_READBACK_MISMATCH' })
    }
  }

  /** @param {unknown} txLease */
  const clearControlRecordVerified = async txLease => {
    if (typeof preferences.remove === 'function') {
      await preferences.remove({ key: STORAGE_KEYS.masterPasswordRotationTx }, txLease)
    } else {
      await preferences.set({ key: STORAGE_KEYS.masterPasswordRotationTx, value: '' }, txLease)
    }
    const readBack = await preferences.get({ key: STORAGE_KEYS.masterPasswordRotationTx })
    if (readBack.value !== null && readBack.value !== undefined && readBack.value !== '') {
      throw Object.assign(new Error('ROTATION_CONTROL_CLEAR_VERIFY_FAILED'), { code: 'ROTATION_CONTROL_CLEAR_VERIFY_FAILED' })
    }
  }

  /**
   * Execute a full dual-slot master password & KEK rotation transaction.
   * @param {{
   *   currentPassword: string,
   *   newPassword: string,
   *   sessionRevision?: number,
   *   transactionId?: string,
   *   onPhase?: (phase: string, detail?: Record<string, unknown>) => void,
   *   faultInjector?: Record<string, () => Promise<void> | void>,
   * }} request
   */
  const rotate = async ({
    currentPassword,
    newPassword,
    sessionRevision,
    transactionId,
    onPhase,
    faultInjector,
  }) => {
    if (inFlight) {
      throw Object.assign(new Error('ROTATION_ALREADY_IN_PROGRESS'), { code: 'ROTATION_ALREADY_IN_PROGRESS' })
    }
    inFlight = true
    /** @type {{ token: object, bindNativeTxContext: (ctx: { txnId: string, ownerId: string, epoch: number } | null) => void, revoke: () => void } | null} */
    let exclusiveTxHandle = null
    const bridge = resolveNativeBridge()
    /** @type {any} */
    let nativeState = null

    try {
      // Fail-Closed if a previous interrupted rotation or rollbackFailed record exists.
      const existing = await probeMasterPasswordRotation({ preferences })
      if (existing.pending || existing.blocked) {
        restoreState.blocked = true
        restoreState.message = existing.rollbackFailed
          ? '检测到上次主密码修改回滚未完成，请保留现有应用数据。'
          : '检测到未完成的主密码修改事务，请先完成恢复。'
        throw Object.assign(
          new Error(existing.rollbackFailed ? 'ROTATION_ROLLBACK_FAILED_BLOCKED' : 'ROTATION_RECOVERY_REQUIRED'),
          { code: existing.rollbackFailed ? 'ROTATION_ROLLBACK_FAILED_BLOCKED' : 'ROTATION_RECOVERY_REQUIRED', rollbackFailed: Boolean(existing.rollbackFailed) },
        )
      }
      const protectedList = await getProtectedParticipants()
      // G-06 preparation order: auth verifier -> protected modules (passwords, chat) -> native SQLite.
      // Pre-DECISION compensation runs in strict reverse order: native SQLite -> chat -> passwords -> auth.
      const participants = [
        createAuthRotationParticipant(authStore, sessionRevision),
        ...protectedList,
      ]

      let nativePrepared = false
      let nativeTargetDecided = false
      let nativeFinalized = false

      if (bridge && typeof bridge.prepareRotationTransaction === 'function') {
        participants.push({
          id: 'kanata-sqlite',
          async prepare(ctx) {
            const res = await bridge.prepareRotationTransaction({
              txnId: ctx.transactionId,
              ownerId: ctx.ownerId,
              epoch: ctx.epoch,
              expectedSeq: nativeState.sequence,
              expectedDigest: nativeState.recordDigest,
              currentPassword: ctx.currentPassword,
              newPassword: ctx.newPassword,
            })
            nativeState = { ...nativeState, ...res }
            nativePrepared = true
            return {
              participantId: 'kanata-sqlite',
              previousSlot: res.previousGenerationId || 'absent',
              targetSlot: res.targetGenerationId || 'absent',
              previousDigest: res.previousEnvelopeSha256Hex || '',
              targetDigest: res.targetEnvelopeSha256Hex || res.recoveryVerifierDigest || 'sqlite-prepared',
              metadata: {
                dekFingerprintBefore: res.dekFingerprintBefore || '',
                dekFingerprintAfter: res.dekFingerprintAfter || '',
                recoveryVerifierDigest: res.recoveryVerifierDigest || '',
              },
            }
          },
          async commitTarget(ctx) {
            const applied = await bridge.applyRotationTarget({
              txnId: ctx.transactionId,
              ownerId: nativeState.ownerId,
              epoch: nativeState.epoch,
              newPassword: ctx.newPassword,
            })
            return applied
          },
          async rollbackPrepared() {
            // Preserve target generation until FINALIZED(previous); Native convergence happens during persistFinalized(previous).
            if (!nativePrepared) return
            if (typeof bridge.probeState === 'function') {
              const probed = await bridge.probeState()
              if (!probed || !probed.initialized) {
                throw Object.assign(new Error('NATIVE_ROLLBACK_STATE_INVALID'), { code: 'NATIVE_ROLLBACK_STATE_INVALID' })
              }
            }
          },
          async cleanupRetired(ctx) {
            if (typeof bridge.cleanupRotationRetired === 'function') {
              await bridge.cleanupRotationRetired({
                txnId: ctx.transactionId,
                direction: ctx.direction,
              })
            }
          },
        })
      }

      const nextEpoch = ++epochCounter
      const durableControl = {
        async enterGate(ctx) {
          restoreState.blocked = true
          restoreState.busy = true
          restoreState.message = '正在安全更新主密码与密钥封装...'

          await writerAdmission.closeAndDrain({
            reason: 'master_password_rotation',
            timeoutMs: drainTimeoutMs,
            extraDrainHooks: typeof drainApplicationStores === 'function' ? [drainApplicationStores] : [],
          })
          exclusiveTxHandle = writerAdmission.issueExclusiveTxToken('master_password_rotation')

          let resolvedEpoch = ctx.epoch
          if (bridge && typeof bridge.beginRotationGateAndDrain === 'function') {
            const probed = await bridge.probeState()
            if (!probed || !probed.initialized || probed.blocked) {
              throw Object.assign(new Error('NATIVE_TX_CONTROL_BLOCKED'), { code: 'TX_CONTROL_BLOCKED' })
            }
            const gated = await bridge.beginRotationGateAndDrain({
              txnId: ctx.transactionId,
              ownerId: ctx.ownerId,
              epoch: Math.max((probed.epoch || 0) + 1, ctx.epoch),
              expectedSeq: probed.sequence,
              expectedDigest: probed.recordDigest,
              participants: ctx.participants,
            })
            nativeState = gated
            resolvedEpoch = gated.epoch
            exclusiveTxHandle.bindNativeTxContext({
              txnId: gated.txnId || ctx.transactionId,
              ownerId: gated.ownerId || ctx.ownerId,
              epoch: gated.epoch,
            })
          }

          try {
            await persistControlRecordVerified({
              protocolVersion: ctx.protocolVersion,
              transactionId: ctx.transactionId,
              ownerId: ctx.ownerId,
              epoch: resolvedEpoch,
              state: ROTATION_TX_STATE.GATE,
              decisionDirection: '',
              participants: ctx.participants,
              slots: {},
              preparedDigest: '',
              updatedAtMs: Date.now(),
            }, exclusiveTxHandle.token)
          } catch (persistGateErr) {
            // Avoid leaving an orphaned Native STATE_GATE without a matching JS control record.
            if (bridge && nativeState && typeof bridge.recoverRotationAuthoritative === 'function') {
              await bridge.recoverRotationAuthoritative({
                password: currentPassword,
                ownerId: nativeState.ownerId || ownerId,
              }).catch(() => {})
            }
            throw persistGateErr
          }

          return { lease: exclusiveTxHandle.token, epoch: resolvedEpoch }
        },
        async persistPrepared(record) {
          await persistControlRecordVerified(record, exclusiveTxHandle?.token)
        },
        async persistDecision(record) {
          if (bridge && nativeState && record.decisionDirection === 'target') {
            if (typeof bridge.commitRotationDecision !== 'function') {
              throw Object.assign(new Error('NATIVE_DECISION_COMMIT_UNAVAILABLE'), { code: 'NATIVE_DECISION_COMMIT_UNAVAILABLE' })
            }
            try {
              const decided = await bridge.commitRotationDecision({
                txnId: record.transactionId,
                ownerId: nativeState.ownerId,
                epoch: nativeState.epoch,
                expectedSeq: nativeState.sequence,
                expectedDigest: nativeState.recordDigest,
                preparedDigest: nativeState.preparedDigest,
                direction: 'target',
                currentPassword,
              })
              const decidedHead = decided?.headRecord || decided
              if (decidedHead?.kind !== 'kanata-master-password-rotation'
                || decidedHead.txnId !== record.transactionId
                || decidedHead.ownerId !== nativeState.ownerId
                || Number(decidedHead.epoch) !== Number(nativeState.epoch)
                || decidedHead.state !== ROTATION_TX_STATE.DECISION
                || decidedHead.decisionDirection !== 'target'
                || decidedHead.inputDigest !== nativeState.inputDigest
                || !/^[a-f0-9]{64}$/.test(String(decidedHead.recordDigest || ''))) {
                throw Object.assign(new Error('NATIVE_DECISION_READBACK_MISMATCH'), { code: 'NATIVE_DECISION_READBACK_MISMATCH' })
              }
              nativeState = { ...nativeState, ...decidedHead }
              nativeTargetDecided = true
            } catch (commitErr) {
              // A rejected/lost Capacitor callback is ambiguous: re-read the authenticated Native head.
              // Only an exact unchanged PREPARED cursor proves that DECISION(target) did not commit.
              let observed = null
              try { observed = await bridge.probeState() } catch {}
              const head = observed?.headRecord
              const sameIdentity = head?.kind === 'kanata-master-password-rotation'
                && head.txnId === record.transactionId
                && head.ownerId === nativeState.ownerId
                && Number(head.epoch) === Number(nativeState.epoch)
              const targetCommitted = sameIdentity
                && (head.state === ROTATION_TX_STATE.DECISION || head.state === ROTATION_TX_STATE.FINALIZED)
                && head.decisionDirection === 'target'
                && head.inputDigest === nativeState.inputDigest
                && Number(head.sequence) > Number(nativeState.sequence)
                && /^[a-f0-9]{64}$/.test(String(head.recordDigest || ''))
              const definitelyNotCommitted = sameIdentity
                && head.state === ROTATION_TX_STATE.PREPARED
                && Number(head.sequence) === Number(nativeState.sequence)
                && head.recordDigest === nativeState.recordDigest
                && head.inputDigest === nativeState.inputDigest
              if (targetCommitted) {
                nativeState = { ...nativeState, ...head }
                nativeTargetDecided = true
                restoreState.blocked = true
                restoreState.message = 'Native 已提交不可逆改密决策，正在等待安全恢复；请使用新主密码。'
                Object.assign(commitErr, { postDecision: true, nativeDecisionConfirmed: true })
              } else if (!definitelyNotCommitted) {
                restoreState.blocked = true
                restoreState.message = 'Native 改密决策状态无法确认，已保持写入关闭以保护数据。'
                Object.assign(commitErr, { postDecision: true, nativeDecisionUnknown: true })
              }
              throw commitErr
            }
          }
          try {
            await persistControlRecordVerified(record, exclusiveTxHandle?.token)
          } catch (persistErr) {
            if (nativeTargetDecided && persistErr && typeof persistErr === 'object') {
              // Native DECISION(target) is already durable and irreversible; forbid JS rollback to previous!
              Object.assign(persistErr, { postDecision: true })
            }
            throw persistErr
          }
        },
        async persistFinalized(record) {
          if (bridge && nativeState && !nativeFinalized) {
            if (record.decisionDirection === 'previous') {
              // Native may be in STATE_GATE (if an earlier JS participant failed before kanata-sqlite.prepare)
              // or STATE_PREPARED. Converge authoritatively to FINALIZED(previous) instead of calling finalize on GATE.
              if (typeof bridge.recoverRotationAuthoritative === 'function') {
                const rec = await bridge.recoverRotationAuthoritative({
                  password: currentPassword,
                  ownerId: nativeState.ownerId || ownerId,
                })
                nativeState = { ...nativeState, ...rec }
                nativeFinalized = true
              }
            } else if (typeof bridge.finalizeRotationTransaction === 'function') {
              const fin = await bridge.finalizeRotationTransaction({
                txnId: record.transactionId,
                ownerId: nativeState.ownerId,
                epoch: nativeState.epoch,
                expectedSeq: nativeState.sequence,
                expectedDigest: nativeState.recordDigest,
                preparedDigest: nativeState.preparedDigest,
                password: newPassword,
              })
              nativeState = { ...nativeState, ...fin }
              nativeFinalized = true
            }
          }
          await persistControlRecordVerified(record, exclusiveTxHandle?.token)
        },
        async persistRollbackFailed(record) {
          await persistControlRecordVerified(record, exclusiveTxHandle?.token)
          restoreState.blocked = true
          restoreState.busy = false
          restoreState.message = '主密码修改回滚未完成，已保护现有数据，请勿删除或强清应用数据。'
        },
        async reopenAfterFinalized(record) {
          if (record.state !== ROTATION_TX_STATE.FINALIZED) {
            throw Object.assign(new Error('ROTATION_NOT_FINALIZED'), { code: 'ROTATION_NOT_FINALIZED' })
          }
          await clearControlRecordVerified(exclusiveTxHandle?.token)
          exclusiveTxHandle?.revoke()
          exclusiveTxHandle = null

          const reopened = await writerAdmission.reopenAfterVerifiedReady(async () => {
            const check = await probeMasterPasswordRotation({ preferences })
            if (check.pending || check.blocked) {
              return { allowed: false, reason: 'ROTATION_CONTROL_STILL_PRESENT' }
            }
            if (bridge && typeof bridge.probeState === 'function') {
              const nativeProbed = await bridge.probeState()
              if (!nativeProbed || nativeProbed.blocked || nativeProbed.state !== 'FINALIZED') {
                return { allowed: false, reason: 'NATIVE_ROTATION_NOT_FINALIZED' }
              }
            }
            return { allowed: true, reason: 'ROTATION_FINALIZED_VERIFIED' }
          })
          if (!reopened.reopened) {
            throw Object.assign(new Error('ROTATION_REOPEN_REFUSED'), { code: 'WRITER_ADMISSION_REOPEN_REFUSED' })
          }
          restoreState.blocked = false
          restoreState.busy = false
          restoreState.message = ''
        },
      }

      return await changeMasterPasswordTransaction({
        currentPassword,
        newPassword,
        transactionId,
        ownerId,
        epoch: nextEpoch,
        participants,
        durableControl,
        onPhase,
        faultInjector,
      })
    } finally {
      exclusiveTxHandle?.revoke()
      restoreState.busy = false
      inFlight = false
    }
  }

  /**
   * Idempotent cold-start or explicit recovery for any pending master-password rotation.
   * Jointly probes both JS rotation control record and optional Native durable control root.
   * @param {string} password
   */
  const recover = async password => {
    if (inFlight) {
      throw Object.assign(new Error('ROTATION_ALREADY_IN_PROGRESS'), { code: 'ROTATION_ALREADY_IN_PROGRESS' })
    }
    inFlight = true
    /** @type {{ token: object, bindNativeTxContext: (ctx: { txnId: string, ownerId: string, epoch: number } | null) => void, revoke: () => void } | null} */
    let txHandle = null
    try {
      const bridge = resolveNativeBridge()
      const probed = await probeMasterPasswordRotation({ preferences })
      let nativeProbed = null
      if (bridge && typeof bridge.probeState === 'function') {
        try {
          nativeProbed = await bridge.probeState()
        } catch (probeErr) {
          restoreState.blocked = true
          restoreState.message = '无法读取 Native 改密权威状态，已保持写入关闭。'
          writerAdmission.markClosed('native_rotation_probe_failed')
          throw Object.assign(new Error('NATIVE_ROTATION_STATE_UNVERIFIABLE'), {
            code: 'NATIVE_ROTATION_STATE_UNVERIFIABLE',
            cause: probeErr,
          })
        }
      }
      let authority = { isRotation: false, record: probed.record, direction: probed.record?.decisionDirection || '', nativeState: '' }
      if (bridge && nativeProbed) {
        try {
          authority = reconcileNativeRotationControlRecord(probed.pending ? probed.record : null, nativeProbed)
        } catch (authorityErr) {
          restoreState.blocked = true
          restoreState.message = 'Native 与 JS 改密状态不一致，已保持写入关闭并保留恢复材料。'
          writerAdmission.markClosed('native_rotation_authority_conflict')
          throw authorityErr
        }
      }
      const nativeHead = nativeProbed?.headRecord || null
      const nativeRotationBlocked = Boolean(
        nativeProbed?.blocked && nativeHead?.kind === 'kanata-master-password-rotation',
      )

      if (!probed.pending || !probed.record) {
        if (!nativeRotationBlocked) {
          return { recovered: true, direction: 'none', alreadyClean: true, cleanupErrors: [] }
        }
        // With no JS participant journal, only an orphaned Native GATE is safe to auto-abort.
        // PREPARED/DECISION requires the missing JS slot bindings and therefore remains blocked.
        if (nativeHead?.state !== ROTATION_TX_STATE.GATE) {
          restoreState.blocked = true
          restoreState.message = 'Native 改密事务缺少 JS 参与者日志，已保留全部数据并禁止自动恢复。'
          writerAdmission.markClosed('native_rotation_js_journal_missing')
          throw Object.assign(new Error('ROTATION_JS_CONTROL_MISSING'), { code: 'ROTATION_JS_CONTROL_MISSING' })
        }
        restoreState.blocked = true
        restoreState.busy = true
        await writerAdmission.closeAndDrain({ reason: 'master_password_rotation_native_recovery', timeoutMs: drainTimeoutMs })
        const rec = await bridge.recoverRotationAuthoritative({ password, ownerId })
        const reopened = await writerAdmission.reopenAfterVerifiedReady(async () => {
          const check = await probeMasterPasswordRotation({ preferences })
          if (check.pending || check.blocked) return { allowed: false, reason: 'ROTATION_CONTROL_STILL_PRESENT' }
          const postNative = await bridge.probeState()
          const postHead = postNative?.headRecord
          if (!postNative || postNative.blocked || postHead?.state !== ROTATION_TX_STATE.FINALIZED
            || postHead?.decisionDirection !== 'previous' || postHead?.txnId !== nativeHead.txnId) {
            return { allowed: false, reason: 'NATIVE_ROTATION_NOT_FINALIZED_PREVIOUS' }
          }
          return { allowed: true, reason: 'NATIVE_ROTATION_RECOVERED' }
        })
        if (!reopened.reopened) {
          throw Object.assign(new Error('ROTATION_REOPEN_REFUSED'), { code: 'WRITER_ADMISSION_REOPEN_REFUSED' })
        }
        restoreState.blocked = false
        restoreState.busy = false
        restoreState.message = ''
        return {
          recovered: true,
          direction: rec?.convergedDirection || 'previous',
          alreadyClean: false,
          cleanupErrors: [],
        }
      }

      if (probed.rollbackFailed) {
        restoreState.blocked = true
        writerAdmission.markClosed('rotation_rollback_failed')
        throw Object.assign(new Error('ROTATION_ROLLBACK_FAILED_BLOCKED'), {
          code: 'ROTATION_ROLLBACK_FAILED_BLOCKED',
          rollbackFailed: true,
        })
      }

      // Authenticate against the direction selected by the authenticated Native head.
      // Native DECISION(target) may be durable while the JS journal still says PREPARED because
      // the Capacitor callback was lost; in that case only the staged target verifier is accepted.
      const recoveryRecord = authority.record || probed.record
      const recoveryDirection = authority.isRotation ? authority.direction : recoveryRecord.decisionDirection
      if (recoveryRecord.state !== ROTATION_TX_STATE.FINALIZED && typeof authStore?.unlockWithPassword === 'function') {
        let authOk = false
        if (recoveryDirection === 'target' && typeof authStore.verifyPasswordRotationTarget === 'function') {
          try {
            await authStore.verifyPasswordRotationTarget({
              newPassword: password,
              slot: recoveryRecord.slots?.auth || null,
            })
            authOk = true
          } catch {
            authOk = false
          }
        } else {
          authOk = await authStore.unlockWithPassword(password, { unlockApp: false })
        }
        if (!authOk) {
          throw Object.assign(new Error('AUTH_FAILED'), { code: 'AUTH_FAILED' })
        }
      }

      restoreState.blocked = true
      restoreState.busy = true
      await writerAdmission.closeAndDrain({
        reason: 'master_password_rotation_recovery',
        timeoutMs: drainTimeoutMs,
        extraDrainHooks: typeof drainApplicationStores === 'function' ? [drainApplicationStores] : [],
      })
      txHandle = writerAdmission.issueExclusiveTxToken('master_password_rotation_recovery')
      if (nativeHead?.txnId) {
        txHandle.bindNativeTxContext({
          txnId: nativeHead.txnId,
          ownerId: nativeHead.ownerId || ownerId,
          epoch: Number(nativeHead.epoch || recoveryRecord.epoch || 1),
        })
      }
      if (authority.reconciled && authority.record) {
        await persistControlRecordVerified(authority.record, txHandle.token)
      }

      const protectedList = await getProtectedParticipants()
      const participants = [
        createAuthRotationParticipant(authStore),
        ...protectedList,
      ]
      if (bridge && typeof bridge.recoverRotationAuthoritative === 'function') {
        participants.push({
          id: 'kanata-sqlite',
          async commitTarget(ctx) {
            return bridge.recoverRotationAuthoritative({ password: ctx.newPassword, ownerId })
          },
          async rollbackPrepared(ctx) {
            return bridge.recoverRotationAuthoritative({ password: ctx.currentPassword, ownerId })
          },
          async cleanupRetired(ctx) {
            if (typeof bridge.cleanupRotationRetired === 'function') {
              await bridge.cleanupRotationRetired({ txnId: ctx.transactionId, direction: ctx.direction })
            }
          },
        })
      }

      const durableControl = {
        async persistDecision(record) {
          await persistControlRecordVerified(record, txHandle?.token)
        },
        async persistFinalized(record) {
          if (bridge && typeof bridge.probeState === 'function' && typeof bridge.recoverRotationAuthoritative === 'function') {
            const curNative = await bridge.probeState()
            const curHead = curNative?.headRecord
            if (!curHead || curHead.kind !== 'kanata-master-password-rotation'
              || curHead.txnId !== record.transactionId) {
              throw Object.assign(new Error('NATIVE_ROTATION_FINALIZE_IDENTITY_MISMATCH'), { code: 'NATIVE_ROTATION_FINALIZE_IDENTITY_MISMATCH' })
            }
            if (curHead.state !== ROTATION_TX_STATE.FINALIZED
              || curHead.decisionDirection !== record.decisionDirection) {
              await bridge.recoverRotationAuthoritative({ password, ownerId: curHead.ownerId || ownerId })
            }
            const finalProbe = await bridge.probeState()
            const finalHead = finalProbe?.headRecord
            if (!finalHead || finalProbe.blocked
              || finalHead.kind !== 'kanata-master-password-rotation'
              || finalHead.txnId !== record.transactionId
              || finalHead.state !== ROTATION_TX_STATE.FINALIZED
              || finalHead.decisionDirection !== record.decisionDirection) {
              throw Object.assign(new Error('NATIVE_ROTATION_FINALIZE_VERIFY_FAILED'), { code: 'NATIVE_ROTATION_FINALIZE_VERIFY_FAILED' })
            }
          }
          await persistControlRecordVerified(record, txHandle?.token)
        },
        async persistRollbackFailed(record) {
          await persistControlRecordVerified(record, txHandle?.token)
          restoreState.blocked = true
          restoreState.message = '主密码修改回滚未完成，已保护现有数据。'
        },
        async reopenAfterFinalized(record) {
          if (record.state !== ROTATION_TX_STATE.FINALIZED) {
            throw Object.assign(new Error('ROTATION_NOT_FINALIZED'), { code: 'ROTATION_NOT_FINALIZED' })
          }
          await clearControlRecordVerified(txHandle?.token)
          txHandle?.revoke()
          txHandle = null
          const reopened = await writerAdmission.reopenAfterVerifiedReady(async () => {
            const check = await probeMasterPasswordRotation({ preferences })
            if (check.pending || check.blocked) return { allowed: false, reason: 'ROTATION_CONTROL_STILL_PRESENT' }
            if (bridge && typeof bridge.probeState === 'function') {
              const postNative = await bridge.probeState()
              const postHead = postNative?.headRecord
              if (!postNative || postNative.blocked || postHead?.state !== ROTATION_TX_STATE.FINALIZED
                || postHead?.decisionDirection !== record.decisionDirection || postHead?.txnId !== record.transactionId) {
                return { allowed: false, reason: 'NATIVE_ROTATION_NOT_FINALIZED' }
              }
            }
            return { allowed: true, reason: 'ROTATION_RECOVERY_VERIFIED' }
          })
          if (!reopened.reopened) {
            throw Object.assign(new Error('ROTATION_REOPEN_REFUSED'), { code: 'WRITER_ADMISSION_REOPEN_REFUSED' })
          }
          restoreState.blocked = false
          restoreState.busy = false
          restoreState.message = ''
        },
      }

      return await recoverMasterPasswordRotation({
        record: recoveryRecord,
        password,
        participants,
        durableControl,
        lease: txHandle.token,
      })
    } finally {
      txHandle?.revoke()
      restoreState.busy = false
      inFlight = false
    }
  }

  return Object.freeze({
    probe: () => probeMasterPasswordRotation({ preferences }),
    rotate,
    recover,
  })
}

/** @type {WeakMap<object, ReturnType<typeof createMasterPasswordRotationCoordinator>>} */
const sharedCoordinators = new WeakMap()

/**
 * Resolve a single shared rotation coordinator per authStore instance so epoch/inFlight state
 * survives settings view unmount/remount and is shared with cold-start recovery.
 * @param {Parameters<typeof createMasterPasswordRotationCoordinator>[0]} options
 */
export function getSharedMasterPasswordRotationCoordinator(options) {
  const key = options.authStore
  if (key && typeof key === 'object') {
    const existing = sharedCoordinators.get(key)
    if (existing) return existing
    const created = createMasterPasswordRotationCoordinator(options)
    sharedCoordinators.set(key, created)
    return created
  }
  return createMasterPasswordRotationCoordinator(options)
}
