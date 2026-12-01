import { Capacitor } from '@capacitor/core'
import { withNativeActivityGuard } from '../../services/nativeActivityGuard.js'
import { writerAdmission } from '../storage/writerAdmission.js'
import {
  getNativeDurableWriterPlugin,
  isNativeDurableWriterAvailable,
} from '../storage/nativeDurableWriter.js'
import {
  AccessControl,
  NativeBiometric
} from '@capgo/capacitor-native-biometric'

export const MASTER_PASSWORD_CREDENTIAL = 'com.yubin.formyself.master-password.v1'
export const API_KEY_CREDENTIAL = 'com.yubin.formyself.ai-api-key.v1'
const USERNAME = 'formyself'

export function createSecureCredentials({
  biometric = NativeBiometric,
  isNative = () => Capacitor.isNativePlatform(),
  admission = writerAdmission,
  nativeWriter = null,
} = {}) {
  const nativeOnly = () => {
    if (!isNative()) throw new Error('SECURE_CREDENTIALS_NATIVE_ONLY')
  }
  const resolveNativeWriter = () => {
    if (nativeWriter) return nativeWriter
    if (isNativeDurableWriterAvailable()) return getNativeDurableWriterPlugin()
    return null
  }
  const withCredentialWriteBarrier = async (scope, leaseOrToken, action) => (
    admission.withWriteLease(
      { scope: 'secure_credentials', label: scope, token: leaseOrToken },
      async activeLease => {
        const writer = resolveNativeWriter()
        if (!writer || typeof writer.acquireCredentialWriteLease !== 'function') {
          return action(null)
        }
        const exclusiveTx = typeof admission.getExclusiveNativeTxContext === 'function'
          ? admission.getExclusiveNativeTxContext(activeLease)
          : null
        const nativeLease = await writer.acquireCredentialWriteLease(
          exclusiveTx ? { scope, exclusiveTx } : { scope },
        )
        if (!nativeLease || typeof nativeLease.leaseId !== 'string' || !nativeLease.leaseId) {
          throw Object.assign(new Error('NATIVE_CREDENTIAL_LEASE_INVALID'), { code: 'WRITER_ADMISSION_CLOSED' })
        }
        try {
          return await action(nativeLease)
        } finally {
          await writer.releaseCredentialWriteLease({ leaseId: nativeLease.leaseId }).catch(() => {})
        }
      },
    )
  )
  const isSaved = async server => {
    if (!isNative()) return false
    try {
      return Boolean((await biometric.isCredentialsSaved({ server })).isSaved)
    } catch {
      return false
    }
  }

  return {
    isNative,
    async storeMasterPassword(password, leaseOrToken = null) {
      nativeOnly()
      await withCredentialWriteBarrier('master_password', leaseOrToken, async () => {
        await biometric.setCredentials({
          username: USERNAME,
          password,
          server: MASTER_PASSWORD_CREDENTIAL,
          accessControl: AccessControl.BIOMETRY_CURRENT_SET
        })
      })
    },
    async deleteMasterPassword(leaseOrToken = null) {
      if (!isNative() || typeof biometric?.deleteCredentials !== 'function') return false
      try {
        await withCredentialWriteBarrier('master_password_delete', leaseOrToken, async () => {
          await biometric.deleteCredentials({ server: MASTER_PASSWORD_CREDENTIAL })
        })
        return true
      } catch {
        return false
      }
    },
    async getMasterPassword(options = {}) {
      nativeOnly()
      const credentials = await withNativeActivityGuard(() => biometric.getSecureCredentials({
        server: MASTER_PASSWORD_CREDENTIAL,
        title: options.title || '解锁 ForMyself',
        reason: options.reason || '验证生物信息以解锁私人空间',
        negativeButtonText: '取消'
      }))
      if (credentials?.username !== USERNAME || !credentials.password) {
        throw new Error('INVALID_MASTER_PASSWORD_CREDENTIAL')
      }
      return credentials.password
    },
    hasMasterPassword: () => isSaved(MASTER_PASSWORD_CREDENTIAL),
    async storeApiKey(apiKey, leaseOrToken = null) {
      nativeOnly()
      const value = String(apiKey || '')
      await withCredentialWriteBarrier('api_key', leaseOrToken, async () => {
        await biometric.setCredentials({
          username: USERNAME,
          password: value,
          server: API_KEY_CREDENTIAL,
          accessControl: AccessControl.NONE
        })
        const stored = await biometric.getCredentials({ server: API_KEY_CREDENTIAL })
        if (stored?.username !== USERNAME || stored.password !== value) {
          throw new Error('API_KEY_WRITE_VERIFICATION_FAILED')
        }
      })
    },
    async getApiKey() {
      nativeOnly()
      // A failed existence check is a read failure, not an absent credential.
      if (!(await biometric.isCredentialsSaved({ server: API_KEY_CREDENTIAL })).isSaved) return ''
      const credentials = await biometric.getCredentials({ server: API_KEY_CREDENTIAL })
      if (credentials?.username !== USERNAME || typeof credentials.password !== 'string') {
        throw new Error('INVALID_API_KEY_CREDENTIAL')
      }
      return credentials.password
    },
    hasApiKey: () => isSaved(API_KEY_CREDENTIAL)
  }
}

export const secureCredentials = createSecureCredentials()
