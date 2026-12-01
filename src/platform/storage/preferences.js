import { Preferences } from '@capacitor/preferences'
import { writerAdmission } from './writerAdmission.js'
import {
  getNativeDurableWriterPlugin,
  isNativeDurableWriterAvailable,
} from './nativeDurableWriter.js'

const defaultPreferenceDriver = Object.freeze({
  get(options) {
    if (isNativeDurableWriterAvailable()) {
      return getNativeDurableWriterPlugin().getPreference(options)
    }
    return Preferences.get(options)
  },
  set(options) {
    if (isNativeDurableWriterAvailable()) {
      return getNativeDurableWriterPlugin().setPreference(options)
    }
    return Preferences.set(options)
  },
  remove(options) {
    if (isNativeDurableWriterAvailable()) {
      return getNativeDurableWriterPlugin().removePreference(options)
    }
    return Preferences.remove(options)
  },
})

export function createPreferenceStorage(
  driver = defaultPreferenceDriver,
  { admission = writerAdmission } = {},
) {
  let mutationChain = Promise.resolve()

  const withNativeTxOptions = (options, leaseOrToken) => {
    const exclusiveTx = typeof admission.getExclusiveNativeTxContext === 'function'
      ? admission.getExclusiveNativeTxContext(leaseOrToken)
      : null
    if (!exclusiveTx) return options
    return { ...options, exclusiveTx }
  }

  const enqueueMutation = (label, operation, leaseOrToken = null) => {
    let lease
    try {
      lease = admission.acquireLease({
        scope: 'preferences',
        label,
        kind: 'write',
        token: leaseOrToken,
      })
    } catch (error) {
      return Promise.reject(error)
    }
    const result = mutationChain
      .catch(() => {})
      .then(() => operation(lease))
      .finally(() => {
        lease.release()
      })
    mutationChain = result.catch(() => {})
    return result
  }

  return Object.freeze({
    async get(options) {
      await mutationChain
      return driver.get(options)
    },
    set(options, leaseOrToken = null) {
      return enqueueMutation(
        `set:${options?.key || ''}`,
        lease => driver.set(withNativeTxOptions(options, lease)),
        leaseOrToken,
      )
    },
    remove(options, leaseOrToken = null) {
      return enqueueMutation(
        `remove:${options?.key || ''}`,
        lease => driver.remove(withNativeTxOptions(options, lease)),
        leaseOrToken,
      )
    },
    async flush() {
      await mutationChain
    },
  })
}

export const preferenceStorage = createPreferenceStorage()

export const readJsonPreference = async (key, fallback) => {
  const { value } = await preferenceStorage.get({ key })
  return value == null ? fallback : JSON.parse(value)
}

export const writeJsonPreference = (key, value, leaseOrToken = null) => (
  preferenceStorage.set({ key, value: JSON.stringify(value) }, leaseOrToken)
)
