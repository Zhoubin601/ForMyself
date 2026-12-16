import {
  isConfirmedLegacyKanataIdentity,
  isExactKanataP7Identity,
} from './kanataP7ProtectedChatRuntime.js'

export const PORTABLE_SETTINGS_ROUTE = Object.freeze({
  LEGACY: 'LEGACY',
  NATIVE_AUTH_REQUIRED: 'NATIVE_AUTH_REQUIRED',
  BLOCKED: 'BLOCKED',
})

async function bounded(action, timeoutMs) {
  let timer
  try {
    return await Promise.race([
      Promise.resolve().then(action),
      new Promise(resolve => { timer = setTimeout(() => resolve(null), timeoutMs) }),
    ])
  } finally {
    clearTimeout(timer)
  }
}

/** Native Android Settings only: a P7 status is never a legacy path or a commit permit. */
export async function resolvePortableSettingsRoute({
  readIdentity, readPreview, isPreviewRegistered, probe, timeoutMs = 2500,
}) {
  const ms = Number.isInteger(timeoutMs) && timeoutMs > 0 && timeoutMs <= 2500 ? timeoutMs : 2500
  try {
    const identity = await bounded(readIdentity, ms)
    if (isConfirmedLegacyKanataIdentity(identity) && identity.platform === 'android') {
      return PORTABLE_SETTINGS_ROUTE.LEGACY
    }
    if (!isExactKanataP7Identity(identity) || readPreview !== true || isPreviewRegistered() !== true) {
      return PORTABLE_SETTINGS_ROUTE.BLOCKED
    }
    const status = await bounded(probe, ms)
    if (status && Object.keys(status).sort().join(',') === 'canCommit,state'
        && status.state === 'NATIVE_REAUTHENTICATION_REQUIRED' && status.canCommit === false) {
      return PORTABLE_SETTINGS_ROUTE.NATIVE_AUTH_REQUIRED
    }
  } catch {
    // Positive evidence only: unknown or failed native adapter must not initiate legacy restore.
  }
  return PORTABLE_SETTINGS_ROUTE.BLOCKED
}
