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
import { sha256Text } from '../shared/crypto/sha256Text.js'
import { reconcileNativeRotationControlRecord } from '../services/masterPasswordChange.js'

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
  let legacyPassword = ''
  let biometricBinding = ''
  let biometricChangeAuthorizedUntil = 0

  const canUnlockWithBiometric = computed(() => (
    hasBiometric.value && (biometricCredentialReady.value || isLegacyPasswordPending.value)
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

  const readNativeRotationAuthority = async jsRecord => {
    if (!Capacitor.isNativePlatform?.() || !Capacitor.isPluginAvailable?.('KanataM6RestoreBridge')) return null
    const bridge = registerPlugin('KanataM6RestoreBridge')
    const nativeProbe = await bridge.probeState()
    return reconcileNativeRotationControlRecord(jsRecord, nativeProbe)
  }

  const readRotationControlRecord = async () => {
    const stored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordRotationTx })
    if (!stored?.value) return null
    return JSON.parse(stored.value)
  }

  const unlockWithPassword = async (inputPassword, { unlockApp = true } = {}) => {
    const revision = sessionRevision.value
    const password = String(inputPassword || '')
    let tx = null
    let nativeAuthority = null
    try {
      tx = await readRotationControlRecord()
      nativeAuthority = await readNativeRotationAuthority(tx && tx.state !== 'OPEN' ? tx : null)
    } catch {
      // A native probe failure or malformed cross-layer transaction must fail closed.
      return false
    }

    const targetDecision = nativeAuthority?.isRotation
      ? nativeAuthority.direction === 'target'
      : tx?.state === 'DECISION' && tx?.decisionDirection === 'target'
    if (targetDecision) {
      const effectiveRecord = nativeAuthority?.record || tx
      if (!effectiveRecord) return false
      const targetStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifierTarget })
      const targetParsed = targetStored?.value ? JSON.parse(targetStored.value) : null
      if (targetParsed?.transactionId && targetParsed.transactionId !== effectiveRecord.transactionId) return false
      const targetNorm = targetParsed ? normalizeMasterPasswordVerifier(targetParsed) : null
      const activeNorm = verifierRecord.value
      const candidate = targetNorm || activeNorm
      if (!candidate) return false
      const expectedDigest = effectiveRecord.slots?.auth?.targetDigest
      if (expectedDigest && verifierDigestOf(candidate) !== expectedDigest) return false
      if (!await verifyMasterPassword(password, candidate)) return false
      if (revision !== sessionRevision.value) return false
      savedMasterPwd.value = password
      if (unlockApp) isLocked.value = false
      return true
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

  const unlockWithBiometric = async ({ unlockApp = true } = {}) => {
    const revision = sessionRevision.value
    try {
      // Start the biometric prompt synchronously so callers can invalidate an in-flight result
      // (e.g. app lock) before its callback resolves. Native authority is checked before using it.
      const biometricPasswordPromise = biometricCredentialReady.value
        ? secureCredentials.getMasterPassword()
        : null
      const txPromise = readRotationControlRecord()
      const [tx, biometricPassword] = await Promise.all([
        txPromise,
        biometricPasswordPromise || Promise.resolve(null),
      ])
      const nativeAuthority = await readNativeRotationAuthority(tx && tx.state !== 'OPEN' ? tx : null)
      let password
      if (biometricCredentialReady.value) {
        password = biometricPassword
      } else if (isLegacyPasswordPending.value && legacyPassword) {
        if (!verifierRecord.value) await saveVerifier(legacyPassword)
        if (!await provisionBiometricCredential(legacyPassword)) return false
        password = legacyPassword
      } else {
        return false
      }
      if (nativeAuthority?.isRotation && nativeAuthority.direction === 'target') {
        const effectiveRecord = nativeAuthority.record
        const targetStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifierTarget })
        const targetParsed = targetStored?.value ? JSON.parse(targetStored.value) : null
        if (targetParsed?.transactionId && targetParsed.transactionId !== effectiveRecord?.transactionId) return false
        const targetNorm = targetParsed ? normalizeMasterPasswordVerifier(targetParsed) : null
        const candidate = targetNorm || verifierRecord.value
        if (!candidate || (effectiveRecord?.slots?.auth?.targetDigest
          && verifierDigestOf(candidate) !== effectiveRecord.slots.auth.targetDigest)
          || !await verifyMasterPassword(password, candidate)) {
          // A stale biometric credential must never unlock after Native DECISION(target).
          biometricCredentialReady.value = false
          return false
        }
      } else if (verifierRecord.value && !await verifyMasterPassword(password, verifierRecord.value)) {
        biometricBinding = ''
        await preferenceStorage.remove({ key: STORAGE_KEYS.masterPasswordBiometricBinding }).catch(() => {})
        biometricCredentialReady.value = false
        return false
      }
      if (revision !== sessionRevision.value) return false
      savedMasterPwd.value = password
      if (unlockApp) isLocked.value = false
      return true
    } catch (error) {
      const retryableCodes = new Set(['10', '11', '15', '16', '17'])
      if (!retryableCodes.has(String(error?.code || ''))) biometricCredentialReady.value = false
      return false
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

  const authorizeBiometricPasswordChange = async () => {
    const revision = sessionRevision.value
    if (!biometricCredentialReady.value) return false
    try {
      const password = await secureCredentials.getMasterPassword({
        title: '安全认证',
        reason: '验证生物信息以重设主密码'
      })
      const valid = verifierRecord.value && await verifyMasterPassword(password, verifierRecord.value)
      if (!valid || revision !== sessionRevision.value) return false
      savedMasterPwd.value = password
      biometricChangeAuthorizedUntil = Date.now() + 2 * 60 * 1000
      return true
    } catch {
      return false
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
  const preparePasswordRotation = async ({ transactionId, currentPassword, newPassword, lease = null }) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'preparePasswordRotation', token: lease },
      async activeLease => {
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
  const commitPasswordRotation = async ({ newPassword, slot = null, revision = sessionRevision.value, lease = null }) => (
    writerAdmission.withBatchLease(
      { scope: 'auth', label: 'commitPasswordRotation', token: lease },
      async activeLease => {
        const shouldRefreshBiometric = biometricCredentialReady.value
        let targetNormalized = null
        const targetStored = await preferenceStorage.get({ key: STORAGE_KEYS.masterPasswordVerifierTarget })
        if (targetStored.value) {
          targetNormalized = normalizeMasterPasswordVerifier(JSON.parse(targetStored.value))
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
    preparePasswordRotation,
    verifyPasswordRotationTarget,
    commitPasswordRotation,
    verifyActivePasswordRotationTarget,
    rollbackPasswordRotation,
    cleanupPasswordRotation,
    lockApp
  }
})
