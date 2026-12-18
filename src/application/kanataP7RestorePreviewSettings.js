import {
  isConfirmedLegacyKanataIdentity,
  isExactKanataP7Identity,
} from './kanataP7ProtectedChatRuntime.js'

const PRODUCT_PACKAGE = 'com.yubin.formyself'
const M6_QA_PACKAGE = 'com.yubin.formyself.m2qa'

export const PORTABLE_SETTINGS_ROUTE = Object.freeze({
  LEGACY: 'LEGACY',
  LEGACY_SYNTHETIC: 'LEGACY_SYNTHETIC',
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
  readIdentity, readStorageRoute, isSyntheticRestoreRegistered,
  readPreview, isPreviewRegistered, probe, timeoutMs = 2500,
}) {
  const ms = Number.isInteger(timeoutMs) && timeoutMs > 0 && timeoutMs <= 2500 ? timeoutMs : 2500
  try {
    const identity = await bounded(readIdentity, ms)
    if (isConfirmedLegacyKanataIdentity(identity) && identity.platform === 'android') {
      if (identity.packageId === M6_QA_PACKAGE) {
        // Existing isolated M6 QA only. Its test plugin cannot prove ordinary product authority.
        return isSyntheticRestoreRegistered?.() === true
          ? PORTABLE_SETTINGS_ROUTE.LEGACY_SYNTHETIC : PORTABLE_SETTINGS_ROUTE.BLOCKED
      }
      if (identity.packageId !== PRODUCT_PACKAGE || typeof readStorageRoute !== 'function') {
        return PORTABLE_SETTINGS_ROUTE.BLOCKED
      }
      const storage = await bounded(readStorageRoute, ms)
      return storage && !Array.isArray(storage) && Object.keys(storage).sort().join(',') === 'packageId,state'
          && storage.packageId === PRODUCT_PACKAGE && storage.state === 'LEGACY'
        ? PORTABLE_SETTINGS_ROUTE.LEGACY : PORTABLE_SETTINGS_ROUTE.BLOCKED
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
  LEGACY_SYNTHETIC: PORTABLE_SETTINGS_ROUTE.LEGACY_SYNTHETIC,
  BLOCKED: PORTABLE_SETTINGS_ROUTE.BLOCKED,
  PICKER_CANCELLED_READ_ONLY: 'PICKER_CANCELLED_READ_ONLY',
  PICKER_SELECTION_DISCARDED: 'PICKER_SELECTION_DISCARDED',
})

/** View ownership only. This cannot grant native authority or survive a view/session change. */
export function createPortableSettingsEntryScope() {
  let epoch = 0
  return {
    invalidate() { epoch += 1 },
    capture(isEligible) {
      const started = epoch
      return () => started === epoch && isEligible() === true
    },
  }
}

/** Settings entry. The native picker requests its own fresh password proof and returns only status. */
export async function runPortableSettingsSelection({
  readIdentity, readStorageRoute, isSyntheticRestoreRegistered,
  isPreviewRegistered, probe, checkSystemPicker, isCurrent,
}) {
  const { LEGACY, LEGACY_SYNTHETIC, BLOCKED, PICKER_CANCELLED_READ_ONLY, PICKER_SELECTION_DISCARDED } = PORTABLE_SETTINGS_SELECTION
  try {
    if (isCurrent() !== true) return BLOCKED
    const route = await resolvePortableSettingsRoute({
      readIdentity, readStorageRoute, isSyntheticRestoreRegistered,
      readPreview: true, isPreviewRegistered, probe,
    })
    if (isCurrent() !== true) return BLOCKED
    if (route === LEGACY || route === LEGACY_SYNTHETIC) return route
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

/** Do not dispatch a retained legacy operation from a stale or nonlegacy Settings route. */
export async function runPortableLegacySettingsAction({
  isCurrent, isAndroid, readRoute, action, denied = false,
}) {
  if (isCurrent() !== true) return denied
  if (isAndroid()) {
    let route
    try { route = await readRoute() } catch { return denied }
    if (route !== PORTABLE_SETTINGS_ROUTE.LEGACY
        && route !== PORTABLE_SETTINGS_ROUTE.LEGACY_SYNTHETIC) return denied
  }
  if (isCurrent() !== true) return denied
  return action()
}
