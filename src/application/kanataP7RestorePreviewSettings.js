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

export const PORTABLE_SETTINGS_SELECTION = Object.freeze({
  LEGACY: PORTABLE_SETTINGS_ROUTE.LEGACY,
  BLOCKED: PORTABLE_SETTINGS_ROUTE.BLOCKED,
  PICKER_CANCELLED_READ_ONLY: 'PICKER_CANCELLED_READ_ONLY',
  PICKER_SELECTION_DISCARDED: 'PICKER_SELECTION_DISCARDED',
})

/** Settings entry. The native picker requests its own fresh password proof and returns only status. */
export async function runPortableSettingsSelection({
  readIdentity, isPreviewRegistered, probe, checkSystemPicker, isCurrent,
}) {
  const { LEGACY, BLOCKED, PICKER_CANCELLED_READ_ONLY, PICKER_SELECTION_DISCARDED } = PORTABLE_SETTINGS_SELECTION
  try {
    if (isCurrent() !== true) return BLOCKED
    const route = await resolvePortableSettingsRoute({
      readIdentity, readPreview: true, isPreviewRegistered, probe,
    })
    if (isCurrent() !== true) return BLOCKED
    if (route === PORTABLE_SETTINGS_ROUTE.LEGACY) return LEGACY
    if (route !== PORTABLE_SETTINGS_ROUTE.NATIVE_AUTH_REQUIRED) return BLOCKED
    // No JS credentials, delegation tokens, URIs or commit capability cross the bridge.
    const result = await checkSystemPicker()
    if (isCurrent() !== true || !result || Object.keys(result).sort().join(',') !== 'canCommit,state'
        || result.canCommit !== false) return BLOCKED
    if (result.state === PICKER_CANCELLED_READ_ONLY) return PICKER_CANCELLED_READ_ONLY
    if (result.state === PICKER_SELECTION_DISCARDED) return PICKER_SELECTION_DISCARDED
  } catch {
    // A missing method, thrown error or native refusal never routes to the legacy picker.
  }
  return BLOCKED
}
