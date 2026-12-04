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
  NATIVE_ROTATION_TX_KIND,
  NATIVE_ROTATION_TX_SCOPE,
  ROTATION_TX_STATE,
  changeMasterPasswordTransaction,
  computeRotationPreparedDigest,
  normalizeNativeRotationProbe,
  parseRotationControlRecord,
  reconcileCrossLayerRotationState,
  recoverMasterPasswordRotation,
} from '../services/masterPasswordChange.js'
import { normalizeMasterPasswordVerifier } from '../services/masterPasswordSecurity.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'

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

export { parseRotationControlRecord }

/**
 * Authoritative cross-layer probe for any pending/interrupted/conflicted/rollback-failed
 * master password rotation transaction across JS persistence and optional Native control root.
 * Preserves throwing `ROTATION_CONTROL_CORRUPT` / `UNSUPPORTED_ROTATION_PROTOCOL_VERSION` when
 * `throwOnCorrupt` is true (default), or returns `CONFLICT_BLOCKED` when `throwOnCorrupt: false`.
 *
 * @param {{
 *   preferences?: import('./contracts').PreferenceDriver,
 *   nativeBridge?: any,
 *   capacitor?: typeof Capacitor,
 *   throwOnCorrupt?: boolean,
 * }} [options]
 */
export async function probeMasterPasswordRotation({
  preferences = defaultPreferenceStorage,
  nativeBridge = null,
  capacitor = Capacitor,
  throwOnCorrupt = true,
} = {}) {
  const stored = await preferences.get({ key: STORAGE_KEYS.masterPasswordRotationTx })
  let jsRecord = null
  let jsParseError = null
  try {
    jsRecord = parseRotationControlRecord(stored?.value ?? null)
  } catch (err) {
    if (throwOnCorrupt) throw err
    jsParseError = err
  }

  const activeBridge = nativeBridge || (isNativeRotationBridgeAvailable(capacitor) ? getNativeBridge() : null)
  const bridgeAvailable = Boolean(activeBridge && typeof activeBridge.probeState === 'function')
  let nativeProbe = null
  let nativeProbeError = null
  if (bridgeAvailable) {
    try {
      nativeProbe = await activeBridge.probeState()
    } catch (err) {
      nativeProbeError = err
    }
  }

  const recon = reconcileCrossLayerRotationState({
    jsRecord,
    jsParseError,
    nativeProbe,
    nativeProbeError,
    bridgeAvailable,
  })

  return {
    ...recon,
    state: jsRecord?.state || recon.authoritativeState || ROTATION_TX_STATE.OPEN,
    decisionDirection: recon.direction === 'target' || recon.direction === 'previous'
      ? recon.direction
      : (jsRecord?.decisionDirection || ''),
    record: jsRecord,
    nativeProbed: nativeProbe,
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
  const boundBridgeOnCreate = resolveNativeBridge()
  if (boundBridgeOnCreate && typeof authStore?.setNativeRotationBridge === 'function') {
    authStore.setNativeRotationBridge(boundBridgeOnCreate)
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
   *   ownerId?: string,
   *   sessionRevision?: number,
   *   transactionId?: string,
   *   onPhase?: (phase: string, detail?: Record<string, unknown>) => void,
   *   faultInjector?: Record<string, () => Promise<void> | void>,
   * }} request
   */
  const rotate = async ({
    currentPassword,
    newPassword,
    ownerId: requestedOwnerId,
    sessionRevision,
    transactionId,
    onPhase,
    faultInjector,
  }) => {
    if (inFlight) {
      throw Object.assign(new Error('ROTATION_ALREADY_IN_PROGRESS'), { code: 'ROTATION_ALREADY_IN_PROGRESS' })
    }
    inFlight = true
    const effectiveOwnerId = (typeof requestedOwnerId === 'string' && requestedOwnerId.trim()) ? requestedOwnerId : ownerId
    /** @type {{ token: object, bindNativeTxContext: (ctx: { txnId: string, ownerId: string, epoch: number } | null) => void, revoke: () => void } | null} */
    let exclusiveTxHandle = null
    const bridge = resolveNativeBridge()
    /** @type {any} */
    let nativeState = null

    try {
      // Fail-Closed if a previous interrupted rotation, conflict, or rollbackFailed record exists.
      const existing = await probeMasterPasswordRotation({
        preferences,
        nativeBridge: bridge,
        capacitor,
        throwOnCorrupt: false,
      })
      if (existing.pending || existing.blocked || existing.conflict || existing.rollbackFailed) {
        restoreState.blocked = true
        restoreState.message = existing.rollbackFailed
          ? '检测到上次主密码修改回滚未完成，请保留现有应用数据。'
          : existing.conflict
            ? '检测到主密码修改状态冲突或控制记录异常，已阻止写入并保留双槽数据。'
            : '检测到未完成的主密码修改事务，请先完成恢复。'
        throw Object.assign(
          new Error(
            existing.rollbackFailed
              ? 'ROTATION_ROLLBACK_FAILED_BLOCKED'
              : existing.conflict
                ? (existing.reasonCode || 'ROTATION_CONFLICT_BLOCKED')
                : 'ROTATION_RECOVERY_REQUIRED',
          ),
          {
            code: existing.rollbackFailed
              ? 'ROTATION_ROLLBACK_FAILED_BLOCKED'
              : existing.conflict
                ? (existing.reasonCode || 'ROTATION_CONFLICT_BLOCKED')
                : 'ROTATION_RECOVERY_REQUIRED',
            rollbackFailed: Boolean(existing.rollbackFailed),
            conflict: Boolean(existing.conflict),
          },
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
                nativePreparedDigest: res.preparedDigest || '',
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
              scope: NATIVE_ROTATION_TX_SCOPE,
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
                ownerId: nativeState.ownerId || effectiveOwnerId,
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
          if (bridge && nativeState && record.decisionDirection === 'target' && typeof bridge.commitRotationDecision === 'function') {
            const expectedNativePrep = nativeState.preparedDigest || ''
            try {
              const decided = await bridge.commitRotationDecision({
                txnId: record.transactionId,
                ownerId: nativeState.ownerId,
                epoch: nativeState.epoch,
                expectedSeq: nativeState.sequence,
                expectedDigest: nativeState.recordDigest,
                preparedDigest: expectedNativePrep,
                direction: 'target',
                currentPassword,
              })
              nativeState = { ...nativeState, ...decided }
              nativeTargetDecided = true
            } catch (bridgeErr) {
              // Bridge callback failed or threw AFTER sending DECISION(target) to Native:
              // ALWAYS re-probe Native persisted header before deciding whether pre-decision rollback is legal.
              let reProbed = null
              let probeErr = null
              if (typeof bridge.probeState === 'function') {
                try {
                  reProbed = await bridge.probeState()
                } catch (err) {
                  probeErr = err
                }
              }
              const norm = !probeErr ? normalizeNativeRotationProbe(reProbed) : null
              const h = norm?.valid ? norm.header : null
              const nativeTargetConfirmed = Boolean(
                h
                && h.txnId === record.transactionId
                && h.ownerId === nativeState.ownerId
                && h.epoch === nativeState.epoch
                && (h.state === 'DECISION' || h.state === 'FINALIZED')
                && h.decisionDirection === 'target'
                && (!expectedNativePrep || h.preparedDigest === expectedNativePrep),
              )
              if (nativeTargetConfirmed && h) {
                nativeTargetDecided = true
                nativeState = {
                  ...nativeState,
                  ...reProbed,
                  state: h.state,
                  decisionDirection: h.decisionDirection,
                  sequence: h.sequence,
                  recordDigest: h.recordDigest,
                  preparedDigest: h.preparedDigest || expectedNativePrep,
                }
                restoreState.blocked = true
                restoreState.message = '检测到主密码修改决策已在底层提交，请验证新密码后完成恢复。'
                throw Object.assign(
                  new Error((bridgeErr && typeof bridgeErr === 'object' && 'message' in bridgeErr) ? String(bridgeErr.message) : 'NATIVE_DECISION_CALLBACK_LOST'),
                  {
                    code: (bridgeErr && typeof bridgeErr === 'object' && 'code' in bridgeErr) ? bridgeErr.code : 'BRIDGE_CALLBACK_LOST',
                    postDecision: true,
                    nativeDecisionConfirmed: true,
                    cause: bridgeErr,
                  },
                )
              }
              const stillIdenticalPrepared = Boolean(
                h
                && h.state === 'PREPARED'
                && h.txnId === record.transactionId
                && h.ownerId === nativeState.ownerId
                && h.epoch === nativeState.epoch
                && h.sequence === nativeState.sequence
                && h.recordDigest === nativeState.recordDigest,
              )
              if (!stillIdenticalPrepared) {
                // Ambiguous / unverifiable Native state after invoking DECISION(target): Fail-Closed without rolling back to previous!
                restoreState.blocked = true
                restoreState.message = '主密码决策状态不可验证，已保持写入保护并保留双槽材料。'
                throw Object.assign(
                  new Error((bridgeErr && typeof bridgeErr === 'object' && 'message' in bridgeErr) ? String(bridgeErr.message) : 'NATIVE_DECISION_AMBIGUOUS'),
                  {
                    code: (bridgeErr && typeof bridgeErr === 'object' && 'code' in bridgeErr) ? bridgeErr.code : 'NATIVE_DECISION_AMBIGUOUS',
                    postDecision: true,
                    ambiguousDecision: true,
                    cause: bridgeErr,
                  },
                )
              }
              throw bridgeErr
            }
          }
          try {
            await persistControlRecordVerified(record, exclusiveTxHandle?.token)
          } catch (persistErr) {
            if (nativeTargetDecided && persistErr && typeof persistErr === 'object') {
              // Native DECISION(target) is already durable and irreversible; forbid JS rollback to previous!
              Object.assign(persistErr, { postDecision: true, nativeDecisionConfirmed: true })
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
                  ownerId: nativeState.ownerId || effectiveOwnerId,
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
          if (bridge && typeof bridge.probeState === 'function') {
            const preNative = await bridge.probeState()
            const preNorm = normalizeNativeRotationProbe(preNative)
            if (!preNorm.valid || !preNorm.header || preNorm.header.blocked || preNorm.header.state !== 'FINALIZED'
              || preNorm.header.txnId !== record.transactionId) {
              throw Object.assign(new Error('NATIVE_ROTATION_NOT_FINALIZED'), {
                code: preNorm.reasonCode || 'NATIVE_ROTATION_NOT_FINALIZED',
              })
            }
          }
          await clearControlRecordVerified(exclusiveTxHandle?.token)
          exclusiveTxHandle?.revoke()
          exclusiveTxHandle = null

          const reopened = await writerAdmission.reopenAfterVerifiedReady(async () => {
            const check = await probeMasterPasswordRotation({
              preferences,
              nativeBridge: bridge,
              capacitor,
              throwOnCorrupt: false,
            })
            if (check.status !== 'CLEAN') {
              return { allowed: false, reason: check.reasonCode || 'ROTATION_CONTROL_STILL_PRESENT' }
            }
            if (bridge && typeof bridge.probeState === 'function') {
              const nativeProbed = await bridge.probeState()
              const postNorm = normalizeNativeRotationProbe(nativeProbed)
              if (!postNorm.valid || !postNorm.header || postNorm.header.blocked || postNorm.header.state !== 'FINALIZED'
                || postNorm.header.txnId !== record.transactionId) {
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
          await authStore?.refreshRotationState?.({ nativeBridge: bridge }).catch(() => {})
        },
      }

      return await changeMasterPasswordTransaction({
        currentPassword,
        newPassword,
        transactionId,
        ownerId: effectiveOwnerId,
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
      await authStore?.refreshRotationState?.({ nativeBridge: bridge }).catch(() => {})
    }
  }

  /**
   * Idempotent cold-start or explicit recovery for any pending master-password rotation.
   * Jointly reconciles both JS rotation control record and optional Native durable control root,
   * treating persisted Native DECISION(target) as authoritative and irreversible.
   * @param {string} password
   */
  const recover = async password => {
    if (inFlight) {
      throw Object.assign(new Error('ROTATION_ALREADY_IN_PROGRESS'), { code: 'ROTATION_ALREADY_IN_PROGRESS' })
    }
    inFlight = true
    const bridge = resolveNativeBridge()
    /** @type {{ token: object, bindNativeTxContext: (ctx: { txnId: string, ownerId: string, epoch: number } | null) => void, revoke: () => void } | null} */
    let txHandle = null
    try {
      const probed = await probeMasterPasswordRotation({
        preferences,
        nativeBridge: bridge,
        capacitor,
        throwOnCorrupt: false,
      })

      if (probed.status === 'CLEAN') {
        return { recovered: true, direction: 'none', alreadyClean: true, cleanupErrors: [] }
      }

      if (probed.status === 'NATIVE_NON_ROTATION_BLOCKED') {
        throw Object.assign(new Error('NATIVE_TX_CONTROL_BLOCKED'), {
          code: 'TX_CONTROL_BLOCKED',
          nonRotation: true,
        })
      }

      if (probed.status === 'ROLLBACK_FAILED' || probed.rollbackFailed) {
        restoreState.blocked = true
        writerAdmission.markClosed('rotation_rollback_failed')
        throw Object.assign(new Error('ROTATION_ROLLBACK_FAILED_BLOCKED'), {
          code: 'ROTATION_ROLLBACK_FAILED_BLOCKED',
          rollbackFailed: true,
        })
      }

      if (probed.status === 'CONFLICT_BLOCKED' || probed.conflict) {
        restoreState.blocked = true
        restoreState.message = '主密码修改控制状态冲突或无法验证，已锁定写入并保留双槽材料。'
        writerAdmission.markClosed('rotation_conflict_blocked')
        throw Object.assign(new Error(probed.reasonCode || 'ROTATION_CONFLICT_BLOCKED'), {
          code: probed.reasonCode || 'ROTATION_CONFLICT_BLOCKED',
          conflict: true,
        })
      }

      if (probed.action === 'RECOVER_PREVIOUS_NATIVE_ONLY' || probed.action === 'RECOVER_TARGET_NATIVE_ONLY') {
        const nativeDir = probed.direction === 'target' ? 'target' : 'previous'
        if (typeof authStore?.unlockWithPassword === 'function') {
          const authOk = await authStore.unlockWithPassword(password, {
            unlockApp: false,
            nativeBridge: bridge,
          })
          if (!authOk) {
            throw Object.assign(new Error('AUTH_FAILED'), { code: 'AUTH_FAILED' })
          }
        }
        restoreState.blocked = true
        restoreState.busy = true
        await writerAdmission.closeAndDrain({
          reason: 'master_password_rotation_native_recovery',
          timeoutMs: drainTimeoutMs,
          extraDrainHooks: typeof drainApplicationStores === 'function' ? [drainApplicationStores] : [],
        })
        const effectiveNativeOwner = probed.nativeHeader?.ownerId || ownerId
        txHandle = writerAdmission.issueExclusiveTxToken('master_password_rotation_native_recovery')
        if (probed.nativeHeader?.txnId) {
          txHandle.bindNativeTxContext({
            txnId: probed.nativeHeader.txnId,
            ownerId: effectiveNativeOwner,
            epoch: probed.nativeHeader.epoch,
          })
        }

        const rawProtectedList = typeof getProtectedParticipants === 'function'
          ? (await getProtectedParticipants()) || []
          : []
        const jsParticipants = rawProtectedList.filter(p => p && p.id !== 'kanata-sqlite' && p.id !== 'auth')
        /** @type {Array<{ participantId: string, message: string }>} */
        const cleanupErrors = []
        let rec = null

        if (nativeDir === 'target') {
          // Converge Auth + ALL JS protected participants (Vault, Chat/Archives) BEFORE Native FINALIZED
          // so an interrupted native-only recovery never leaves Native FINALIZED while JS domains stay on OLD_PW.
          if (typeof authStore?.commitPasswordRotation === 'function') {
            await authStore.commitPasswordRotation({
              newPassword: password,
              slot: null,
              revision: authStore.sessionRevision,
              lease: txHandle.token,
            })
            if (typeof authStore.verifyActivePasswordRotationTarget === 'function') {
              await authStore.verifyActivePasswordRotationTarget({
                newPassword: password,
                slot: null,
              })
            }
          }
          for (const participant of jsParticipants) {
            if (typeof participant.commitTarget === 'function') {
              await participant.commitTarget({
                transactionId: probed.nativeHeader.txnId,
                newPassword: password,
                slot: null,
                lease: txHandle.token,
              })
            }
            if (typeof participant.verifyActiveTarget === 'function') {
              await participant.verifyActiveTarget({
                transactionId: probed.nativeHeader.txnId,
                newPassword: password,
                slot: null,
                lease: txHandle.token,
              })
            }
          }

          if (typeof bridge.applyRotationTarget === 'function' && probed.nativeHeader?.state === 'DECISION') {
            await bridge.applyRotationTarget({
              txnId: probed.nativeHeader.txnId,
              ownerId: effectiveNativeOwner,
              epoch: probed.nativeHeader.epoch,
              newPassword: password,
            })
            const postApply = await bridge.probeState()
            const postNorm = normalizeNativeRotationProbe(postApply)
            const h = postNorm.valid ? postNorm.header : probed.nativeHeader
            rec = typeof bridge.finalizeRotationTransaction === 'function'
              ? await bridge.finalizeRotationTransaction({
                  txnId: h.txnId,
                  ownerId: h.ownerId,
                  epoch: h.epoch,
                  expectedSeq: h.sequence,
                  expectedDigest: h.recordDigest,
                  preparedDigest: h.preparedDigest,
                  password,
                })
              : await bridge.recoverRotationAuthoritative({ password, ownerId: effectiveNativeOwner })
          } else {
            rec = await bridge.recoverRotationAuthoritative({ password, ownerId: effectiveNativeOwner })
          }

          if (typeof authStore?.cleanupPasswordRotation === 'function') {
            try {
              await authStore.cleanupPasswordRotation({ lease: txHandle.token })
            } catch (err) {
              cleanupErrors.push({ participantId: 'auth', message: err instanceof Error ? err.message : String(err) })
            }
          }
          for (const participant of jsParticipants) {
            if (typeof participant.cleanupRetired === 'function') {
              try {
                await participant.cleanupRetired({
                  transactionId: probed.nativeHeader.txnId,
                  direction: 'target',
                  slot: null,
                  password,
                  newPassword: password,
                  lease: txHandle.token,
                })
              } catch (err) {
                cleanupErrors.push({ participantId: participant.id || 'unknown', message: err instanceof Error ? err.message : String(err) })
              }
            }
          }
          if (typeof bridge.cleanupRotationRetired === 'function') {
            try {
              await bridge.cleanupRotationRetired({ txnId: probed.nativeHeader.txnId, direction: 'target' })
            } catch (err) {
              cleanupErrors.push({ participantId: 'kanata-sqlite', message: err instanceof Error ? err.message : String(err) })
            }
          }
        } else {
          for (const participant of [...jsParticipants].reverse()) {
            if (typeof participant.rollbackPrepared === 'function') {
              await participant.rollbackPrepared({
                transactionId: probed.nativeHeader.txnId,
                currentPassword: password,
                slot: null,
                lease: txHandle.token,
              })
            }
          }
          if (typeof authStore?.rollbackPasswordRotation === 'function') {
            await authStore.rollbackPasswordRotation({
              currentPassword: password,
              lease: txHandle.token,
            })
          }
          rec = await bridge.recoverRotationAuthoritative({ password, ownerId: effectiveNativeOwner })
          if (typeof authStore?.cleanupPasswordRotation === 'function') {
            try {
              await authStore.cleanupPasswordRotation({ lease: txHandle.token })
            } catch (err) {
              cleanupErrors.push({ participantId: 'auth', message: err instanceof Error ? err.message : String(err) })
            }
          }
          for (const participant of jsParticipants) {
            if (typeof participant.cleanupRetired === 'function') {
              try {
                await participant.cleanupRetired({
                  transactionId: probed.nativeHeader.txnId,
                  direction: 'previous',
                  slot: null,
                  password,
                  currentPassword: password,
                  lease: txHandle.token,
                })
              } catch (err) {
                cleanupErrors.push({ participantId: participant.id || 'unknown', message: err instanceof Error ? err.message : String(err) })
              }
            }
          }
          if (typeof bridge.cleanupRotationRetired === 'function') {
            try {
              await bridge.cleanupRotationRetired({ txnId: probed.nativeHeader.txnId, direction: 'previous' })
            } catch (err) {
              cleanupErrors.push({ participantId: 'kanata-sqlite', message: err instanceof Error ? err.message : String(err) })
            }
          }
        }

        if (cleanupErrors.length > 0) {
          let activeAuthDigest = ''
          try {
            const storedAuth = await preferences.get({ key: STORAGE_KEYS.masterPasswordVerifier })
            if (storedAuth?.value) {
              const normAuth = normalizeMasterPasswordVerifier(JSON.parse(storedAuth.value))
              if (normAuth) {
                activeAuthDigest = sha256Text(JSON.stringify({
                  version: normAuth.version,
                  algorithm: normAuth.algorithm,
                  iterations: normAuth.iterations,
                  salt: normAuth.salt,
                  verifier: normAuth.verifier,
                }))
              }
            }
          } catch {}

          const retryParticipants = Array.from(new Set([
            'auth',
            ...jsParticipants.map(p => p.id),
            ...(probed.nativeHeader ? ['kanata-sqlite'] : []),
          ]))
          /** @type {Record<string, any>} */
          const retrySlots = Object.fromEntries(retryParticipants.map(id => {
            if (id === 'auth') {
              return [id, {
                participantId: 'auth',
                previousSlot: STORAGE_KEYS.masterPasswordVerifier,
                targetSlot: STORAGE_KEYS.masterPasswordVerifier,
                targetDigest: activeAuthDigest || 'recovered-active',
                metadata: { nativeRecoveryPlaceholder: true },
              }]
            }
            if (id === 'kanata-sqlite') {
              return [id, {
                participantId: 'kanata-sqlite',
                previousSlot: '',
                targetSlot: '',
                targetDigest: 'recovered-active',
                metadata: {
                  nativeRecoveryPlaceholder: true,
                  ...(probed.nativeHeader?.preparedDigest ? { nativePreparedDigest: probed.nativeHeader.preparedDigest } : {}),
                },
              }]
            }
            return [id, {
              participantId: id,
              previousSlot: '',
              targetSlot: '',
              targetDigest: 'recovered-active',
              metadata: { nativeRecoveryPlaceholder: true },
            }]
          }))

          const retryPreparedDigest = nativeDir === 'target'
            ? computeRotationPreparedDigest({
                protocolVersion: MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
                transactionId: probed.nativeHeader.txnId,
                ownerId: effectiveNativeOwner,
                epoch: probed.nativeHeader.epoch,
                participants: retryParticipants,
                slots: retrySlots,
              })
            : ''

          await persistControlRecordVerified({
            protocolVersion: MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
            scope: NATIVE_ROTATION_TX_SCOPE,
            transactionId: probed.nativeHeader.txnId,
            ownerId: effectiveNativeOwner,
            epoch: probed.nativeHeader.epoch,
            state: ROTATION_TX_STATE.FINALIZED,
            decisionDirection: nativeDir,
            abortOnly: nativeDir !== 'target',
            cleanupPending: true,
            cleanupErrors,
            participants: retryParticipants,
            slots: retrySlots,
            preparedDigest: retryPreparedDigest,
            updatedAtMs: Date.now(),
          }, txHandle.token)

          restoreState.blocked = true
          restoreState.busy = false
          restoreState.message = '主密码修改后归档或残留清理未完成，已保持恢复锁定，可安全重试恢复。'
          throw Object.assign(new Error('ROTATION_CLEANUP_FAILED'), {
            code: 'ROTATION_CLEANUP_FAILED',
            direction: nativeDir,
            cleanupErrors,
            finalized: true,
            recovered: false,
          })
        }

        txHandle.revoke()
        txHandle = null
        const reopened = await writerAdmission.reopenAfterVerifiedReady(async () => {
          const check = await probeMasterPasswordRotation({
            preferences,
            nativeBridge: bridge,
            capacitor,
            throwOnCorrupt: false,
          })
          if (check.status !== 'CLEAN') {
            return { allowed: false, reason: check.reasonCode || 'ROTATION_CONTROL_STILL_PRESENT' }
          }
          if (bridge && typeof bridge.probeState === 'function') {
            const postNative = await bridge.probeState()
            const postNorm = normalizeNativeRotationProbe(postNative)
            if (!postNorm.valid || !postNorm.header || postNorm.header.blocked || postNorm.header.state !== 'FINALIZED'
              || postNorm.header.txnId !== probed.nativeHeader.txnId) {
              return { allowed: false, reason: 'NATIVE_ROTATION_NOT_FINALIZED' }
            }
          }
          return { allowed: true, reason: 'NATIVE_ROTATION_RECOVERED' }
        })
        if (!reopened.reopened) {
          throw Object.assign(new Error('ROTATION_REOPEN_REFUSED'), { code: 'WRITER_ADMISSION_REOPEN_REFUSED' })
        }
        restoreState.blocked = false
        restoreState.busy = false
        restoreState.message = ''
        await authStore?.refreshRotationState?.({ nativeBridge: bridge }).catch(() => {})
        return {
          recovered: true,
          direction: rec?.convergedDirection || nativeDir,
          alreadyClean: false,
          cleanupErrors,
        }
      }

      if (!probed.record) {
        throw Object.assign(new Error('ROTATION_RECORD_MISSING'), { code: 'ROTATION_CONTROL_CORRUPT' })
      }

      const authoritativeDirection = probed.direction === 'target' ? 'target' : 'previous'
      const needsReconcileDecision = probed.action === 'RECONCILE_TARGET_FROM_NATIVE'
      const authRequired = needsReconcileDecision
        || probed.record.state !== ROTATION_TX_STATE.FINALIZED
        || Boolean(probed.record.cleanupPending)
      // Authenticate recovery password against the cross-layer authoritative direction BEFORE any transition:
      // when Native has already persisted DECISION(target), OLD_PWD MUST fail and NEW_PWD MUST be required!
      if (authRequired && typeof authStore?.unlockWithPassword === 'function') {
        const authOk = await authStore.unlockWithPassword(password, {
          unlockApp: false,
          nativeBridge: bridge,
        })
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
      const boundNative = probed.nativeHeader
      const effectiveNativeOwner = boundNative?.ownerId || probed.record.ownerId || ownerId
      if (boundNative?.blocked && boundNative?.txnId) {
        txHandle.bindNativeTxContext({
          txnId: boundNative.txnId,
          ownerId: effectiveNativeOwner,
          epoch: boundNative.epoch,
        })
      }

      // If Native has already entered DECISION(target) or FINALIZED(target) while JS still held PREPARED,
      // rebuild & persist JS DECISION(target) BEFORE committing any participant so JS cannot drift back to previous.
      let recordToRecover = probed.record
      if (needsReconcileDecision) {
        recordToRecover = {
          ...probed.record,
          state: ROTATION_TX_STATE.DECISION,
          decisionDirection: 'target',
          updatedAtMs: Date.now(),
        }
        await persistControlRecordVerified(recordToRecover, txHandle.token)
      }

      const protectedList = await getProtectedParticipants()
      const participants = [
        createAuthRotationParticipant(authStore),
        ...protectedList,
      ]
      if (bridge && typeof bridge.probeState === 'function') {
        participants.push({
          id: 'kanata-sqlite',
          async commitTarget(ctx) {
            const curRaw = await bridge.probeState()
            const curNorm = normalizeNativeRotationProbe(curRaw)
            const h = curNorm.valid ? curNorm.header : null
            if (!h || h.kind !== NATIVE_ROTATION_TX_KIND || h.txnId !== ctx.transactionId || h.ownerId !== effectiveNativeOwner) {
              throw Object.assign(new Error('NATIVE_ROTATION_IDENTITY_MISMATCH'), { code: 'NATIVE_ROTATION_IDENTITY_MISMATCH' })
            }
            if (h.state === 'FINALIZED' && h.decisionDirection === 'target') {
              return { alreadyFinalized: true, convergedDirection: 'target' }
            }
            if (h.state === 'DECISION' && h.decisionDirection === 'target') {
              if (typeof bridge.applyRotationTarget === 'function') {
                return bridge.applyRotationTarget({
                  txnId: ctx.transactionId,
                  ownerId: h.ownerId,
                  epoch: h.epoch,
                  newPassword: ctx.newPassword,
                })
              }
              return bridge.recoverRotationAuthoritative({ password: ctx.newPassword, ownerId: h.ownerId })
            }
            throw Object.assign(new Error('NATIVE_ROTATION_STATE_INVALID'), { code: 'NATIVE_ROTATION_STATE_INVALID' })
          },
          async verifyActiveTarget() {
            const curRaw = await bridge.probeState()
            const curNorm = normalizeNativeRotationProbe(curRaw)
            const h = curNorm.valid ? curNorm.header : null
            if (!h || h.kind !== NATIVE_ROTATION_TX_KIND || h.decisionDirection !== 'target'
              || (h.state !== 'DECISION' && h.state !== 'FINALIZED')) {
              throw Object.assign(new Error('NATIVE_TARGET_VERIFY_FAILED'), { code: 'NATIVE_TARGET_VERIFY_FAILED' })
            }
          },
          async rollbackPrepared() {
            // Pre-DECISION check only; actual Native rollback convergence to previous happens atomically
            // in persistFinalized(previous) after all JS participants succeed rollback.
            const curRaw = await bridge.probeState()
            const curNorm = normalizeNativeRotationProbe(curRaw)
            const h = curNorm.valid ? curNorm.header : null
            if (!h || (h.state === 'DECISION' && h.decisionDirection === 'target')
              || (h.state === 'FINALIZED' && h.decisionDirection === 'target')) {
              throw Object.assign(new Error('NATIVE_ALREADY_TARGET_DECIDED'), { code: 'NATIVE_ALREADY_TARGET_DECIDED' })
            }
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
          // Recovery never overrides Native DECISION(target); only persists aligned JS DECISION record.
          if (authoritativeDirection === 'target' && record.decisionDirection !== 'target') {
            throw Object.assign(new Error('IRREVERSIBLE_TARGET_DECISION'), { code: 'IRREVERSIBLE_TARGET_DECISION', postDecision: true })
          }
          await persistControlRecordVerified(record, txHandle?.token)
        },
        async persistFinalized(record) {
          if (bridge && typeof bridge.probeState === 'function') {
            const curRaw = await bridge.probeState()
            const curNorm = normalizeNativeRotationProbe(curRaw)
            const h = curNorm.valid ? curNorm.header : null
            if (!h) {
              throw Object.assign(new Error(curNorm.reasonCode || 'NATIVE_STATE_UNVERIFIABLE'), { code: curNorm.reasonCode || 'NATIVE_STATE_UNVERIFIABLE' })
            }
            if (record.decisionDirection === 'target') {
              if (h.state === 'DECISION' && h.decisionDirection === 'target') {
                if (typeof bridge.finalizeRotationTransaction === 'function') {
                  await bridge.finalizeRotationTransaction({
                    txnId: h.txnId,
                    ownerId: h.ownerId,
                    epoch: h.epoch,
                    expectedSeq: h.sequence,
                    expectedDigest: h.recordDigest,
                    preparedDigest: h.preparedDigest,
                    password,
                  })
                } else {
                  await bridge.recoverRotationAuthoritative({ password, ownerId: h.ownerId })
                }
              } else if (!(h.state === 'FINALIZED' && h.decisionDirection === 'target' && h.txnId === record.transactionId)) {
                throw Object.assign(new Error('NATIVE_FINALIZE_STATE_CONFLICT'), { code: 'NATIVE_FINALIZE_STATE_CONFLICT' })
              }
            } else if (record.decisionDirection === 'previous') {
              if (h.blocked && h.kind === NATIVE_ROTATION_TX_KIND) {
                await bridge.recoverRotationAuthoritative({ password, ownerId: h.ownerId || effectiveNativeOwner })
              } else if (!(h.state === 'FINALIZED' && h.txnId === record.transactionId && h.decisionDirection !== 'target')) {
                throw Object.assign(new Error('NATIVE_FINALIZE_PREVIOUS_CONFLICT'), { code: 'NATIVE_FINALIZE_PREVIOUS_CONFLICT' })
              }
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
          if (bridge && typeof bridge.probeState === 'function') {
            const preNative = await bridge.probeState()
            const preNorm = normalizeNativeRotationProbe(preNative)
            if (!preNorm.valid || !preNorm.header || preNorm.header.blocked || preNorm.header.state !== 'FINALIZED'
              || preNorm.header.txnId !== record.transactionId) {
              throw Object.assign(new Error('NATIVE_ROTATION_NOT_FINALIZED'), {
                code: preNorm.reasonCode || 'NATIVE_ROTATION_NOT_FINALIZED',
              })
            }
          }
          await clearControlRecordVerified(txHandle?.token)
          txHandle?.revoke()
          txHandle = null
          const reopened = await writerAdmission.reopenAfterVerifiedReady(async () => {
            const check = await probeMasterPasswordRotation({
              preferences,
              nativeBridge: bridge,
              capacitor,
              throwOnCorrupt: false,
            })
            if (check.status !== 'CLEAN') {
              return { allowed: false, reason: check.reasonCode || 'ROTATION_CONTROL_STILL_PRESENT' }
            }
            if (bridge && typeof bridge.probeState === 'function') {
              const postNative = await bridge.probeState()
              const postNorm = normalizeNativeRotationProbe(postNative)
              if (!postNorm.valid || !postNorm.header || postNorm.header.blocked || postNorm.header.state !== 'FINALIZED'
                || postNorm.header.txnId !== record.transactionId) {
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
          await authStore?.refreshRotationState?.({ nativeBridge: bridge }).catch(() => {})
        },
      }

      const result = await recoverMasterPasswordRotation({
        record: recordToRecover,
        password,
        participants,
        durableControl,
        lease: txHandle.token,
      })
      return {
        ...result,
        reconciledFromNative: needsReconcileDecision,
      }
    } finally {
      txHandle?.revoke()
      restoreState.busy = false
      inFlight = false
      await authStore?.refreshRotationState?.({ nativeBridge: bridge }).catch(() => {})
    }
  }

  return Object.freeze({
    probe: () => probeMasterPasswordRotation({
      preferences,
      nativeBridge: resolveNativeBridge(),
      capacitor,
      throwOnCorrupt: false,
    }),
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
