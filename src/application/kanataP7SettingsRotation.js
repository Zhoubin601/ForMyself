// @ts-check
import { isConfirmedLegacyKanataIdentity } from './kanataP7ProtectedChatRuntime.js'

export const NATIVE_SETTINGS_ROTATION_PLUGIN = 'KanataP7SettingsRotation'
export const NATIVE_RUNTIME_CAPABILITY_PLUGIN = 'KanataRuntimeCapability'
const PROTOCOL = 'kanata-p7-native-settings-rotation-v1'
const PRODUCT_PACKAGE = 'com.yubin.formyself'

export const SETTINGS_ROTATION_ROUTE = Object.freeze({
  LEGACY: 'LEGACY', NATIVE: 'NATIVE', BLOCKED: 'BLOCKED',
})

/** @param {unknown} value @returns {value is Record<string, unknown>} */
function isRecord(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
}

/** @param {() => unknown} call @param {number} timeoutMs */
async function probeWithDeadline(call, timeoutMs) {
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let timer
  try {
    return await Promise.race([
      Promise.resolve().then(call),
      new Promise(resolve => { timer = setTimeout(() => resolve(null), timeoutMs) }),
    ])
  } finally { if (timer !== undefined) clearTimeout(timer) }
}

/**
 * Read-only UI routing. A registered native transport owns the route, even if
 * unhealthy; failure may never fall through to the legacy password mutation.
 * The ordinary APK does not register this plugin until native ownership, both
 * writer gates and durable recovery are ready; the QA plugin is not an alias.
 * @param {{
 *   readIdentity: () => unknown,
 *   readStorageRoute: () => unknown,
 *   isNativeRegistered: () => unknown,
 *   probe: () => unknown,
 *   timeoutMs?: number,
 * }} adapters
 */
export async function resolveSettingsRotationRoute({ readIdentity, readStorageRoute, isNativeRegistered, probe, timeoutMs = 2500 }) {
  const { LEGACY, NATIVE, BLOCKED } = SETTINGS_ROTATION_ROUTE
  const budget = Number.isSafeInteger(timeoutMs) && timeoutMs > 0 && timeoutMs <= 2500 ? timeoutMs : 2500
  try {
    const identity = await probeWithDeadline(readIdentity, budget)
    if (!isRecord(identity) || !isConfirmedLegacyKanataIdentity(identity)) return BLOCKED
    if (identity.platform === 'web') return LEGACY
    if (identity.platform !== 'android' || identity.packageId !== PRODUCT_PACKAGE) return BLOCKED
    const storage = await probeWithDeadline(readStorageRoute, budget)
    if (!isRecord(storage) || Object.keys(storage).sort().join(',') !== 'packageId,state'
        || storage.packageId !== identity.packageId) return BLOCKED
    const registered = isNativeRegistered()
    if (storage.state === 'LEGACY') return registered === false ? LEGACY : BLOCKED
    if (storage.state !== 'SQLITE_CONFIGURED' || registered !== true) return BLOCKED
    const reply = await probeWithDeadline(probe, budget)
    return isRecord(reply) && Object.keys(reply).sort().join(',') === 'packageId,protocol,state'
      && reply.packageId === PRODUCT_PACKAGE && reply.protocol === PROTOCOL
      && reply.state === 'READY_FOR_NATIVE_CONFIRMATION' ? NATIVE : BLOCKED
  } catch {
    return BLOCKED
  }
}

/**
 * The native transport collects both credentials, rechecks authority at action
 * time, and returns only the final disposition, never a token, password, or key.
 * @param {() => unknown} begin
 * @returns {Promise<'COMPLETED'|'CANCELLED'|'RECOVERY_PENDING'|'UNKNOWN'>}
 */
export async function beginNativeSettingsRotation(begin) {
  try {
    const reply = await begin()
    if (isRecord(reply) && Object.keys(reply).join(',') === 'state'
        && (reply.state === 'COMPLETED' || reply.state === 'CANCELLED'
            || reply.state === 'RECOVERY_PENDING')) return reply.state
  } catch { /* The native transaction might already be pending. */ }
  return 'UNKNOWN'
}
