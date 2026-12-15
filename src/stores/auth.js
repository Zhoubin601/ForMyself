import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { Capacitor, registerPlugin } from '@capacitor/core'
import { NativeBiometric } from '@capgo/capacitor-native-biometric'
import { STORAGE_KEYS } from '../platform/storage/keys.js'
import { preferenceStorage } from '../platform/storage/preferences.js'
import { restoreState } from '../platform/storage/restoreState.js'
import { writerAdmission } from '../platform/storage/writerAdmission.js'
import { secureCredentials } from '../platform/security/secureCredentials.js'
import {
  createMasterPasswordVerifier,
  masterPasswordVerifierEquals,
  normalizeMasterPasswordVerifier,
  validateNewMasterPassword,
  verifyMasterPassword
} from '../services/masterPasswordSecurity.js'
import {
  parseRotationControlRecord,
  reconcileCrossLayerRotationState
} from '../services/masterPasswordChange.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'

export const useAuthStore = defineStore('auth', () => {
  const isLocked = ref(true)
  const sessionRevision = ref(0)
  const hasMasterPassword = ref(false)
  const savedMasterPwd = ref('')
  const hasBiometric = ref(false)
  const biometricCredentialReady = ref(false)
  const isLegacyPasswordPending = ref(false)
  const isDataLoaded = ref(false)
  const loadError = ref('')
  const verifierRecord = ref(null)
  const hasPendingRotation = ref(false)
  let legacyPassword = ''
  let biometricBinding = ''
  let biometricChangeAuthorizedUntil = 0
  let biometricUnlockAttemptSeq = 0
  let activeBiometricUnlockSeq = 0
  let biometricChangeAttemptSeq = 0
  let activeBiometricChangeSeq = 0
  let boundNativeRotationBridge = null
  let cachedNativeRotationBridge = null

  const resolveNativeRotationBridge = (override = null) => {
    if (override) return override
    if (boundNativeRotationBridge) return boundNativeRotationBridge
    if (Capacitor?.getPlatform?.() === 'android' && Capacitor?.isPluginAvailable?.('KanataM6RestoreBridge')) {
      if (!cachedNativeRotationBridge) cachedNativeRotationBridge = registerPlugin('KanataM6RestoreBridge')
      return cachedNativeRotationBridge
    }
    return null
  }

  const setNativeRotationBridge = bridge => {
    boundNativeRotationBridge = bridge || null
  }

  const canUnlockWithBiometric = computed(() => (
    hasBiometric.value && !hasPendingRotation.value && (biometricCredentialReady.value || isLegacyPasswordPending.value)
  ))
  const needsBiometricSetup = computed(() => (
    hasBiometric.value && hasMasterPassword.value && !biometricCredentialReady.value
  ))

  const saveVerifier = async (password, parentLease = null) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'saveVerifier', token: parentLease },
      async lease => {
        const verifier = await createMasterPasswordVerifier(password)
        const previous = verifierRecord.value
        try {
          await preferenceStorage.set({
            key: STORAGE_KEYS.masterPasswordVerifier,
            value: JSON.stringify(verifier)
          }, lease)
          const stored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
          const normalized = normalizeMasterPasswordVerifier(JSON.parse(stored.value || 'null'))
          if (!masterPasswordVerifierEquals(verifier, normalized)) throw new Error('MASTER_PASSWORD_VERIFIER_WRITE_FAILED')
          verifierRecord.value = normalized
          return normalized
        } catch (error) {
          try {
            if (previous) {
              await preferenceStorage.set({
                key: STORAGE_KEYS.masterPasswordVerifier,
                value: JSON.stringify(previous)
              }, lease)
            } else {
              await preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordVerifier }, lease)
            }
          } catch {
            error.rollbackFailed = true
          }
          throw error
        }
      },
    )
  )

  const refreshBiometricAvailability = async () => {
    if (!Capacitor.isNativePlatform()) {
      hasBiometric.value = false
      biometricCredentialReady.value = false
      return
    }
    try {
      const result = await NativeBiometric.isAvailable()
      hasBiometric.value = Boolean(result.isAvailable && result.strongBiometryIsAvailable !== false)
      biometricCredentialReady.value = Boolean(
        hasBiometric.value
        && verifierRecord.value
        && biometricBinding === verifierRecord.value.verifier
        && await secureCredentials.hasMasterPassword()
      )
    } catch {
      hasBiometric.value = false
      biometricCredentialReady.value = false
    }
  }

  const loadAuthData = async (options = {}) => {
    loadError.value = ''
    try {
      const [verifierResult, legacyResult, bindingResult] = await Promise.all([
        preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier }),
        preferenceStorage.get({ key: STORAGE_KEYS.legacyMasterPassword }),
        preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordBiometricBinding })
      ])
      if (verifierResult.value) {
        verifierRecord.value = normalizeMasterPasswordVerifier(JSON.parse(verifierResult.value))
        if (!verifierRecord.value) throw new Error('INVALID_MASTER_PASSWORD_VERIFIER')
      }
      legacyPassword = String(legacyResult.value || '')
      biometricBinding = String(bindingResult.value || '')
      isLegacyPasswordPending.value = Boolean(legacyPassword)
      hasMasterPassword.value = Boolean(verifierRecord.value || legacyPassword)
      await probeRotationAuthority({ updateReactive: true }).catch(() => {
        hasPendingRotation.value = true
      })
      if (options.checkBiometric !== false) await refreshBiometricAvailability()
    } catch (error) {
      console.error('读取授权数据失败', error)
      loadError.value = '安全设置读取失败，请勿卸载应用'
    } finally {
      isDataLoaded.value = true
    }
  }

  const provisionBiometricCredential = async (password, parentLease = null) => {
    if (restoreState.blocked) return false
    if (!hasBiometric.value || !Capacitor.isNativePlatform() || !verifierRecord.value) {
      biometricCredentialReady.value = false
      return false
    }
    try {
      return await writerAdmission.withBatchLease(
        { scope: 'auth', label: 'provisionBiometricCredential', token: parentLease },
        async lease => {
          try {
            await secureCredentials.storeMasterPassword(password, lease)
            biometricBinding = verifierRecord.value.verifier
            await preferenceStorage.set({
              key: STORAGE_KEYS.masterPasswordBiometricBinding,
              value: biometricBinding
            }, lease)
            biometricCredentialReady.value = await secureCredentials.hasMasterPassword()
            return biometricCredentialReady.value
          } catch {
            biometricBinding = ''
            await preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordBiometricBinding }, lease).catch(() => {})
            biometricCredentialReady.value = false
            return false
          }
        },
      )
    } catch {
      biometricCredentialReady.value = false
      return false
    }
  }

  const probeRotationAuthority = async ({ nativeBridge = null, updateReactive = false } = {}) => {
    const txStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordRotationTx })
    let jsRecord = null
    let jsParseError = null
    try {
      jsRecord = parseRotationControlRecord(txStored?.value ?? null)
    } catch (err) {
      jsParseError = err
    }
    const activeBridge = resolveNativeRotationBridge(nativeBridge)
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
    if (updateReactive) {
      hasPendingRotation.value = Boolean(recon.pending || recon.rollbackFailed || recon.conflict)
    }
    return { recon, jsRecord, nativeProbe, bridgeAvailable }
  }

  const refreshRotationState = ({ nativeBridge = null } = {}) => (
    probeRotationAuthority({ nativeBridge, updateReactive: true })
  )

  const unlockWithPassword = async (inputPassword, { unlockApp = true, nativeBridge = null } = {}) => {
    const revision = sessionRevision.value
    const password = String(inputPassword || '')
    let authority
    try {
      authority = await probeRotationAuthority({ nativeBridge, updateReactive: true })
    } catch {
      return false
    }
    const { recon, jsRecord } = authority
    if (recon.unlockMode === 'BLOCKED') {
      return false
    }
    const activeBridge = resolveNativeRotationBridge(nativeBridge)

    if (recon.unlockMode === 'TARGET') {
      try {
        let matchesTarget = false
        let targetRaw = null
        let targetNorm = null
        let expectedTargetDigest = jsRecord?.slots?.auth?.targetDigest || ''
        if (!expectedTargetDigest && activeBridge && typeof activeBridge.readRotationRecoveryMaterial === 'function') {
          try {
            const mat = await activeBridge.readRotationRecoveryMaterial({
              txnId: recon.transactionId,
              ownerId: recon.ownerId,
              epoch: recon.epoch,
            })
            if (!mat || mat.txnId !== recon.transactionId
              || mat.ownerId !== recon.ownerId
              || Number(mat.epoch) !== Number(recon.epoch)) {
              return false
            }
            expectedTargetDigest = typeof mat.auth?.targetDigest === 'string' ? mat.auth.targetDigest : ''
          } catch {
            return false
          }
        }
        const targetStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifierTarget })
        if (targetStored?.value) {
          targetRaw = JSON.parse(targetStored.value)
          targetNorm = normalizeMasterPasswordVerifier(targetRaw)
          if (!targetNorm) return false
          const expectedTxnId = recon.transactionId || jsRecord?.transactionId || ''
          if (expectedTxnId && targetRaw?.transactionId !== expectedTxnId) {
            return false
          }
          if (!expectedTargetDigest && !jsRecord && activeBridge && typeof activeBridge.readRotationRecoveryMaterial === 'function') {
            return false
          }
          if (expectedTargetDigest && verifierDigestOf(targetNorm) !== expectedTargetDigest) {
            return false
          }
          matchesTarget = await verifyMasterPassword(password, targetNorm)
        } else {
          // Target verifier already promoted onto active slot before final cleanup:
          // refuse unless jsRecord or Native recovery material explicitly binds targetDigest to the active verifier.
          if (!expectedTargetDigest) return false
          const activeStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
          const activeNorm = activeStored?.value
            ? normalizeMasterPasswordVerifier(JSON.parse(activeStored.value))
            : null
          if (!activeNorm || verifierDigestOf(activeNorm) !== expectedTargetDigest) {
            return false
          }
          matchesTarget = await verifyMasterPassword(password, activeNorm)
        }
        if (!matchesTarget) return false
        if (revision !== sessionRevision.value) return false
        savedMasterPwd.value = password
        if (unlockApp) isLocked.value = false
        return true
      } catch {
        return false
      }
    }

    if (recon.unlockMode === 'PREVIOUS') {
      try {
        const activeStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
        const activeNorm = activeStored?.value
          ? normalizeMasterPasswordVerifier(JSON.parse(activeStored.value))
          : verifierRecord.value
        let expectedPrevDigest = jsRecord?.slots?.auth?.previousDigest || ''
        if (!expectedPrevDigest && !jsRecord && activeBridge && typeof activeBridge.readRotationRecoveryMaterial === 'function') {
          try {
            const mat = await activeBridge.readRotationRecoveryMaterial({
              txnId: recon.transactionId,
              ownerId: recon.ownerId,
              epoch: recon.epoch,
            })
            if (!mat || mat.txnId !== recon.transactionId
              || mat.ownerId !== recon.ownerId
              || Number(mat.epoch) !== Number(recon.epoch)) {
              return false
            }
            expectedPrevDigest = typeof mat.auth?.previousDigest === 'string' ? mat.auth.previousDigest : ''
          } catch {
            return false
          }
        }
        if (activeNorm && !expectedPrevDigest && !jsRecord && activeBridge && typeof activeBridge.readRotationRecoveryMaterial === 'function') {
          return false
        }
        if (expectedPrevDigest && (!activeNorm || verifierDigestOf(activeNorm) !== expectedPrevDigest)) {
          return false
        }
        const validPrev = activeNorm
          ? await verifyMasterPassword(password, activeNorm)
          : Boolean(legacyPassword) && password === legacyPassword
        if (!validPrev) return false
        if (revision !== sessionRevision.value) return false
        savedMasterPwd.value = password
        if (unlockApp) isLocked.value = false
        return true
      } catch {
        return false
      }
    }

    const valid = verifierRecord.value
      ? await verifyMasterPassword(password, verifierRecord.value)
      : Boolean(legacyPassword) && password === legacyPassword
    if (!valid) return false

    if (!verifierRecord.value) await saveVerifier(password)
    if (revision !== sessionRevision.value) return false
    savedMasterPwd.value = password
    if (unlockApp) isLocked.value = false
    return true
  }

  const invalidateBiometricAttempts = () => {
    biometricUnlockAttemptSeq += 1
    activeBiometricUnlockSeq = 0
    biometricChangeAttemptSeq += 1
    activeBiometricChangeSeq = 0
  }

  const unlockWithBiometric = async ({ unlockApp = true, nativeBridge = null } = {}) => {
    if (activeBiometricUnlockSeq !== 0) return false
    const revision = sessionRevision.value
    const attemptSeq = ++biometricUnlockAttemptSeq
    activeBiometricUnlockSeq = attemptSeq
    const isStillCurrent = () => (
      attemptSeq === biometricUnlockAttemptSeq && revision === sessionRevision.value
    )
    const isActiveUnlockAllowed = recon => Boolean(
      recon
      && !recon.pending
      && !recon.blocked
      && !recon.rollbackFailed
      && !recon.conflict
      && recon.unlockMode === 'ACTIVE',
    )
    try {
      const authority = await probeRotationAuthority({ nativeBridge, updateReactive: true })
      if (!isStillCurrent()) return false
      if (!isActiveUnlockAllowed(authority.recon)) {
        return false
      }
      let password
      if (biometricCredentialReady.value) {
        password = await secureCredentials.getMasterPassword()
      } else if (isLegacyPasswordPending.value && legacyPassword) {
        if (!verifierRecord.value) await saveVerifier(legacyPassword)
        if (!isStillCurrent()) return false
        if (!await provisionBiometricCredential(legacyPassword)) return false
        password = legacyPassword
      } else {
        return false
      }
      if (!isStillCurrent() || typeof password !== 'string' || !password) return false

      // Re-verify cross-layer rotation/blocking authority AFTER OS biometric prompt resolves
      // so rotation/blocking/takeover mid-prompt can never be bypassed by a delayed biometric result.
      const postAuthority = await probeRotationAuthority({ nativeBridge, updateReactive: true })
      if (!isStillCurrent() || !isActiveUnlockAllowed(postAuthority.recon)) {
        return false
      }

      if (verifierRecord.value && !await verifyMasterPassword(password, verifierRecord.value)) {
        if (!isStillCurrent()) return false
        biometricBinding = ''
        await writerAdmission.withBatchLease(
          { scope: 'auth', label: 'unlockWithBiometricClearBinding' },
          lease => preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordBiometricBinding }, lease),
        ).catch(() => {})
        biometricCredentialReady.value = false
        return false
      }
      if (!isStillCurrent()) return false
      savedMasterPwd.value = password
      if (unlockApp) isLocked.value = false
      return true
    } catch (error) {
      if (!isStillCurrent()) return false
      const errMsg = String(error?.message || '')
      const retryableCodes = new Set(['10', '11', '13', '15', '16', '17', 'user_cancel', 'USER_CANCELED'])
      if (!retryableCodes.has(String(error?.code || '')) && !/cancel/i.test(errMsg)) {
        biometricCredentialReady.value = false
      }
      return false
    } finally {
      if (activeBiometricUnlockSeq === attemptSeq) {
        activeBiometricUnlockSeq = 0
      }
    }
  }

  const finalizeLegacyMigration = async () => {
    if (!isLegacyPasswordPending.value || !savedMasterPwd.value || !verifierRecord.value) return false
    if (!await verifyMasterPassword(savedMasterPwd.value, verifierRecord.value)) return false
    return writerAdmission.withBatchLease(
      { scope: 'auth', label: 'finalizeLegacyMigration' },
      async lease => {
        await preferenceStorage.remove({ key: STORAGE_KEYS.legacyMasterPassword }, lease)
        legacyPassword = ''
        isLegacyPasswordPending.value = false
        return true
      },
    )
  }

  const setMasterPassword = async newPassword => {
    if (String(newPassword || '').length < 4) return false
    await saveVerifier(newPassword)
    savedMasterPwd.value = newPassword
    hasMasterPassword.value = true
    isLocked.value = false
    return true
  }

  const validatePasswordChange = async (oldPassword, newPassword, confirmation) => {
    const nextError = validateNewMasterPassword(newPassword, confirmation)
    if (nextError) return nextError
    if (!savedMasterPwd.value || oldPassword !== savedMasterPwd.value) return '原密码错误'
    return null
  }

  const authorizeBiometricPasswordChange = async ({ nativeBridge = null } = {}) => {
    if (activeBiometricChangeSeq !== 0) return false
    const revision = sessionRevision.value
    const attemptSeq = ++biometricChangeAttemptSeq
    activeBiometricChangeSeq = attemptSeq
    const isStillCurrent = () => (
      attemptSeq === biometricChangeAttemptSeq && revision === sessionRevision.value
    )
    if (!biometricCredentialReady.value || hasPendingRotation.value) {
      activeBiometricChangeSeq = 0
      return false
    }
    try {
      const authority = await probeRotationAuthority({ nativeBridge, updateReactive: true })
      if (!isStillCurrent()) return false
      if (authority.recon.pending || authority.recon.blocked || authority.recon.rollbackFailed
        || authority.recon.conflict || authority.recon.unlockMode !== 'ACTIVE') {
        return false
      }
      const password = await secureCredentials.getMasterPassword({
        title: '安全认证',
        reason: '验证生物信息以重设主密码'
      })
      if (!isStillCurrent() || typeof password !== 'string' || !password) return false
      const postAuthority = await probeRotationAuthority({ nativeBridge, updateReactive: true })
      if (!isStillCurrent() || postAuthority.recon.pending || postAuthority.recon.blocked
        || postAuthority.recon.rollbackFailed || postAuthority.recon.conflict
        || postAuthority.recon.unlockMode !== 'ACTIVE') {
        return false
      }
      const valid = verifierRecord.value && await verifyMasterPassword(password, verifierRecord.value)
      if (!valid || !isStillCurrent()) return false
      savedMasterPwd.value = password
      biometricChangeAuthorizedUntil = Date.now() + 2 * 60 * 1000
      return true
    } catch {
      return false
    } finally {
      if (activeBiometricChangeSeq === attemptSeq) {
        activeBiometricChangeSeq = 0
      }
    }
  }

  const validateBiometricPasswordChange = (newPassword, confirmation) => {
    const nextError = validateNewMasterPassword(newPassword, confirmation)
    if (nextError) return nextError
    if (Date.now() > biometricChangeAuthorizedUntil) return '生物认证已过期，请重新验证'
    biometricChangeAuthorizedUntil = 0
    return null
  }

  const commitPasswordChange = async (newPassword, revision = sessionRevision.value) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'commitPasswordChange' },
      async lease => {
        invalidateBiometricAttempts()
        const shouldRefreshBiometric = biometricCredentialReady.value
        await saveVerifier(newPassword, lease)
        if (revision === sessionRevision.value) savedMasterPwd.value = newPassword
        legacyPassword = ''
        isLegacyPasswordPending.value = false
        await preferenceStorage.remove({ key: STORAGE_KEYS.legacyMasterPassword }, lease).catch(() => {})
        const biometricReady = shouldRefreshBiometric
          ? await provisionBiometricCredential(newPassword, lease)
          : false
        return { biometricReady, biometricAttempted: shouldRefreshBiometric }
      },
    )
  )

  const canonicalVerifierPayload = value => ({
    version: value.version,
    algorithm: value.algorithm,
    iterations: value.iterations,
    salt: value.salt,
    verifier: value.verifier,
  })
  const verifierDigestOf = value => sha256Text(JSON.stringify(canonicalVerifierPayload(value)))

  /**
   * M6-04 dual-slot Auth verifier preparation:
   * - Verifies currentPassword against persisted previous verifier slot.
   * - Creates target verifier for newPassword, writes to masterPasswordVerifierTarget,
   *   and independently reads back & verifies it WITHOUT touching the previous slot.
   */
  const capturePreGateRotationBinding = async ({ currentPassword } = {}) => {
    const prevStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
    const prevNormalized = prevStored.value
      ? normalizeMasterPasswordVerifier(JSON.parse(prevStored.value))
      : verifierRecord.value
    const validCurrent = prevNormalized
      ? await verifyMasterPassword(currentPassword, prevNormalized)
      : Boolean(legacyPassword) && currentPassword === legacyPassword
    if (!validCurrent) {
      throw Object.assign(new Error('AUTH_CURRENT_PASSWORD_INVALID'), { code: 'AUTH_FAILED' })
    }
    return {
      participantId: 'auth',
      previousSlot: STORAGE_KEYS.masterPasswordVerifier,
      targetSlot: '',
      previousDigest: prevNormalized ? verifierDigestOf(prevNormalized) : '',
      targetDigest: '',
    }
  }

  const preparePasswordRotation = async ({ transactionId, currentPassword, newPassword, lease = null }) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'preparePasswordRotation', token: lease },
      async activeLease => {
        invalidateBiometricAttempts()
        const prevStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
        const prevNormalized = prevStored.value
          ? normalizeMasterPasswordVerifier(JSON.parse(prevStored.value))
          : verifierRecord.value
        const validCurrent = prevNormalized
          ? await verifyMasterPassword(currentPassword, prevNormalized)
          : Boolean(legacyPassword) && currentPassword === legacyPassword
        if (!validCurrent) {
          throw Object.assign(new Error('AUTH_CURRENT_PASSWORD_INVALID'), { code: 'AUTH_FAILED' })
        }

        const targetVerifier = await createMasterPasswordVerifier(newPassword)
        const targetRaw = JSON.stringify({ ...targetVerifier, transactionId })
        await preferenceStorage.set({
          key: STORAGE_KEYS.masterPasswordVerifierTarget,
          value: targetRaw,
        }, activeLease)

        const targetStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifierTarget })
        if (!targetStored.value) throw new Error('AUTH_TARGET_VERIFIER_MISSING')
        const targetParsed = JSON.parse(targetStored.value)
        const targetNormalized = normalizeMasterPasswordVerifier(targetParsed)
        if (!masterPasswordVerifierEquals(targetVerifier, targetNormalized)) {
          throw new Error('AUTH_TARGET_VERIFIER_READBACK_MISMATCH')
        }
        if (!await verifyMasterPassword(newPassword, targetNormalized)) {
          throw new Error('AUTH_TARGET_VERIFIER_VERIFY_FAILED')
        }
        // Independent check that previous slot was NOT mutated during PREPARE.
        if (prevNormalized) {
          const prevAgain = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
          const prevAgainNorm = normalizeMasterPasswordVerifier(JSON.parse(prevAgain.value || 'null'))
          if (!masterPasswordVerifierEquals(prevNormalized, prevAgainNorm)) {
            throw new Error('AUTH_PREVIOUS_SLOT_MUTATED')
          }
        }

        return {
          participantId: 'auth',
          previousSlot: STORAGE_KEYS.masterPasswordVerifier,
          targetSlot: STORAGE_KEYS.masterPasswordVerifierTarget,
          previousDigest: prevNormalized ? verifierDigestOf(prevNormalized) : '',
          targetDigest: verifierDigestOf(targetNormalized),
          metadata: {
            version: targetNormalized.version,
            iterations: targetNormalized.iterations,
          },
        }
      },
    )
  )

  const verifyPasswordRotationTarget = async ({ newPassword, slot }) => {
    const stored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifierTarget })
    if (!stored.value) throw new Error('AUTH_TARGET_VERIFIER_MISSING')
    const normalized = normalizeMasterPasswordVerifier(JSON.parse(stored.value))
    if (!normalized) throw new Error('AUTH_TARGET_VERIFIER_INVALID')
    if (slot?.targetDigest && verifierDigestOf(normalized) !== slot.targetDigest) {
      throw new Error('AUTH_TARGET_VERIFIER_DIGEST_MISMATCH')
    }
    if (!await verifyMasterPassword(newPassword, normalized)) {
      throw new Error('AUTH_TARGET_VERIFIER_VERIFY_FAILED')
    }
  }

  /**
   * Post-DECISION(target) idempotent switch of Auth verifier + safe biometric refresh.
   * Biometric failure clears stale binding and disables biometric entry while preserving
   * master password unlock capability.
   */
  const commitPasswordRotation = async ({ newPassword, slot = null, revision = sessionRevision.value, lease = null, p7Target = null }) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'commitPasswordRotation', token: lease },
      async activeLease => {
        // P7 callers must bind promotion to the native decision, never to a loose password match.
        const strict = p7Target !== null
        const txn = strict ? p7Target?.transactionId : null
        const digest = strict ? p7Target?.targetDigest : null
        if (strict && (typeof txn !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(txn)
          || typeof digest !== 'string' || !/^[a-f0-9]{64}$/.test(digest)
          || slot?.participantId !== 'auth' || slot.targetDigest !== digest)) {
          throw new Error('P7_AUTH_TARGET_BINDING_REQUIRED')
        }
        if (!strict) invalidateBiometricAttempts()
        const shouldRefreshBiometric = biometricCredentialReady.value
        let targetNormalized = null
        const targetStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifierTarget })
        if (targetStored.value) {
          const staged = JSON.parse(targetStored.value)
          targetNormalized = normalizeMasterPasswordVerifier(staged)
          if (strict && (!targetNormalized || staged?.transactionId !== txn
            || verifierDigestOf(targetNormalized) !== digest)) {
            throw new Error('P7_AUTH_STAGED_BINDING_MISMATCH')
          }
        }
        if (!targetNormalized) {
          // Idempotent cold-start convergence: check if primary slot already holds target verifier.
          const primaryStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
          const primaryNorm = primaryStored.value ? normalizeMasterPasswordVerifier(JSON.parse(primaryStored.value)) : null
          if (primaryNorm && await verifyMasterPassword(newPassword, primaryNorm)
            && (!slot?.targetDigest || verifierDigestOf(primaryNorm) === slot.targetDigest)) {
            targetNormalized = primaryNorm
          } else {
            throw new Error('AUTH_TARGET_VERIFIER_MISSING')
          }
        }
        if (!await verifyMasterPassword(newPassword, targetNormalized)) {
          throw Object.assign(new Error('AUTH_TARGET_PASSWORD_MISMATCH'), { code: 'AUTH_FAILED' })
        }
        if (strict && verifierDigestOf(targetNormalized) !== digest) throw new Error('P7_AUTH_ACTIVE_BINDING_MISMATCH')
        if (strict) invalidateBiometricAttempts()
        const canonicalTarget = {
          version: targetNormalized.version,
          algorithm: targetNormalized.algorithm,
          iterations: targetNormalized.iterations,
          salt: targetNormalized.salt,
          verifier: targetNormalized.verifier,
        }
        await preferenceStorage.set({
          key: STORAGE_KEYS.masterPasswordVerifier,
          value: JSON.stringify(canonicalTarget),
        }, activeLease)
        const readBack = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
        const readBackNorm = normalizeMasterPasswordVerifier(JSON.parse(readBack.value || 'null'))
        if (!masterPasswordVerifierEquals(canonicalTarget, readBackNorm)) {
          throw new Error('MASTER_PASSWORD_VERIFIER_WRITE_FAILED')
        }
        verifierRecord.value = readBackNorm
        hasMasterPassword.value = true
        if (revision === sessionRevision.value) savedMasterPwd.value = newPassword
        legacyPassword = ''
        isLegacyPasswordPending.value = false
        await preferenceStorage.remove({ key: STORAGE_KEYS.legacyMasterPassword }, activeLease).catch(() => {})

        let biometricReady = false
        // Invalidate stale biometric binding BEFORE refreshing (G-06).
        // Note: NEVER call @capgo/capacitor-native-biometric deleteCredentials() on Android, because
        // NativeBiometric.java calls editor.clear() on the shared NativeBiometricSharedPreferences file,
        // which would wipe API_KEY_CREDENTIAL! Removing masterPasswordBiometricBinding cryptographically
        // revokes the old biometric unlock binding while preserving API_KEY_CREDENTIAL intact.
        biometricBinding = ''
        await preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordBiometricBinding }, activeLease).catch(() => {})
        biometricCredentialReady.value = false
        if (shouldRefreshBiometric) {
          if (hasBiometric.value && Capacitor.isNativePlatform()) {
            try {
              await secureCredentials.storeMasterPassword(newPassword, activeLease)
              const hasCred = await secureCredentials.hasMasterPassword()
              if (hasCred) {
                biometricBinding = readBackNorm.verifier
                await preferenceStorage.set({
                  key: STORAGE_KEYS.masterPasswordBiometricBinding,
                  value: biometricBinding,
                }, activeLease)
                biometricReady = true
                biometricCredentialReady.value = true
              } else {
                biometricBinding = ''
                await preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordBiometricBinding }, activeLease).catch(() => {})
                biometricCredentialReady.value = false
                biometricReady = false
              }
            } catch {
              biometricBinding = ''
              await preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordBiometricBinding }, activeLease).catch(() => {})
              biometricCredentialReady.value = false
              biometricReady = false
            }
          }
        }
        return { biometricReady, biometricAttempted: shouldRefreshBiometric }
      },
    )
  )

  const verifyActivePasswordRotationTarget = async ({ newPassword, slot = null }) => {
    const stored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
    if (!stored.value) throw new Error('AUTH_ACTIVE_VERIFIER_MISSING')
    const normalized = normalizeMasterPasswordVerifier(JSON.parse(stored.value))
    if (!normalized || !await verifyMasterPassword(newPassword, normalized)) {
      throw new Error('AUTH_ACTIVE_VERIFIER_VERIFY_FAILED')
    }
    if (slot?.targetDigest && verifierDigestOf(normalized) !== slot.targetDigest) {
      throw new Error('AUTH_ACTIVE_VERIFIER_DIGEST_MISMATCH')
    }
  }

  /**
   * Pre-DECISION rollback: verify previous verifier slot remains valid for currentPassword.
   * Preserves target slot intact until FINALIZED(previous) cleanup so ROLLBACK_FAILED retains dual-slot materials.
   */
  const rollbackPasswordRotation = async ({ currentPassword, lease = null }) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'rollbackPasswordRotation', token: lease },
      async () => {
        const stored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifier })
        const normalized = stored.value ? normalizeMasterPasswordVerifier(JSON.parse(stored.value)) : null
        const valid = normalized
          ? await verifyMasterPassword(currentPassword, normalized)
          : Boolean(legacyPassword) && currentPassword === legacyPassword
        if (!valid) {
          throw new Error('AUTH_PREVIOUS_VERIFIER_INVALID_ON_ROLLBACK')
        }
      },
    )
  )

  /** Post-FINALIZED idempotent cleanup of target staging verifier slot. */
  const cleanupPasswordRotation = async ({ lease = null } = {}) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'cleanupPasswordRotation', token: lease },
      async activeLease => {
        await preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordVerifierTarget }, activeLease)
      },
    )
  )

  const enableBiometricUnlock = async () => {
    if (!savedMasterPwd.value || !needsBiometricSetup.value) return false
    return provisionBiometricCredential(savedMasterPwd.value)
  }

  const expireSession = ({ lockApp = true } = {}) => {
    invalidateBiometricAttempts()
    sessionRevision.value += 1
    if (lockApp) isLocked.value = true
    savedMasterPwd.value = ''
    biometricChangeAuthorizedUntil = 0
  }

  const lockApp = () => expireSession()
  const enterWithoutUnlock = () => {
    if (isDataLoaded.value && hasMasterPassword.value && !loadError.value) isLocked.value = false
  }

  return {
    isLocked,
    sessionRevision,
    expireSession,
    enterWithoutUnlock,
    hasMasterPassword,
    savedMasterPwd,
    hasBiometric,
    biometricCredentialReady,
    canUnlockWithBiometric,
    needsBiometricSetup,
    isLegacyPasswordPending,
    isDataLoaded,
    loadError,
    hasPendingRotation,
    setNativeRotationBridge,
    refreshRotationState,
    loadAuthData,
    refreshBiometricAvailability,
    enableBiometricUnlock,
    unlockWithPassword,
    unlockWithBiometric,
    finalizeLegacyMigration,
    setMasterPassword,
    validatePasswordChange,
    authorizeBiometricPasswordChange,
    validateBiometricPasswordChange,
    commitPasswordChange,
    capturePreGateRotationBinding,
    preparePasswordRotation,
    verifyPasswordRotationTarget,
    commitPasswordRotation,
    verifyActivePasswordRotationTarget,
    rollbackPasswordRotation,
    cleanupPasswordRotation,
    lockApp
  }
})
