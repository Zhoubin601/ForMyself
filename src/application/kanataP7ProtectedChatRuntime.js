// @ts-check
import { Capacitor, registerPlugin } from '@capacitor/core'
import {
  KANATA_P7_QA_PACKAGE_ID,
  resolveKanataChatEntryIdentity,
} from '../platform/runtime/kanataEntryIdentity.js'

const ANDROID_PACKAGE_ID_PATTERN = /^[a-zA-Z0-9_]+(\.[a-zA-Z0-9_]+)+$/
const REQUIRED_RUNTIME_METHODS = ['release', 'reencrypt', 'suspendPersistence', 'flush']
const REQUIRED_RUNTIME_STATE_FIELDS = ['isDataLoaded', 'loadError', 'saveError']

export const KANATA_P7_RUNTIME_UNAVAILABLE_CODE = 'KANATA_P7_RUNTIME_UNAVAILABLE'
export const KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE = 'KANATA_ENTRY_IDENTITY_UNAVAILABLE'
export const INVALID_P7_PROTECTED_RUNTIME_CODE = 'INVALID_P7_PROTECTED_RUNTIME'

/**
 * @param {string} code
 * @param {string} reason
 */
function createRoutingError(code, reason) {
  return Object.assign(new Error(code), { code, reason })
}

/**
 * @param {unknown} value
 * @param {string} key
 */
function hasOwn(value, key) {
  return Boolean(value && typeof value === 'object' && Object.prototype.hasOwnProperty.call(value, key))
}

/**
 * Positive check for the exact isolated P7 QA Android entry identity.
 * @param {unknown} identity
 * @returns {boolean}
 */
export function isExactKanataP7Identity(identity) {
  if (!identity || typeof identity !== 'object' || Array.isArray(identity)) return false
  if (!hasOwn(identity, 'status') || !hasOwn(identity, 'platform') || !hasOwn(identity, 'packageId') || !hasOwn(identity, 'isP7Qa')) {
    return false
  }
  const record = /** @type {Record<string, unknown>} */ (identity)
  return record.status === 'p7-unavailable'
    && record.platform === 'android'
    && record.packageId === KANATA_P7_QA_PACKAGE_ID
    && record.isP7Qa === true
}

/**
 * Positive check for verified Web or non-P7 Android legacy identities.
 * Rejects unknown, unavailable, P7 QA, or malformed identities.
 * @param {unknown} identity
 * @returns {boolean}
 */
export function isConfirmedLegacyKanataIdentity(identity) {
  if (!identity || typeof identity !== 'object' || Array.isArray(identity)) return false
  if (!hasOwn(identity, 'status') || !hasOwn(identity, 'platform') || !hasOwn(identity, 'isP7Qa')) {
    return false
  }
  const record = /** @type {Record<string, unknown>} */ (identity)
  if (record.status !== 'legacy' || record.isP7Qa !== false) return false
  if (record.platform === 'web') {
    return record.packageId === '' || record.packageId === undefined
  }
  if (record.platform === 'android') {
    return hasOwn(identity, 'packageId')
      && typeof record.packageId === 'string'
      && ANDROID_PACKAGE_ID_PATTERN.test(record.packageId)
      && record.packageId !== KANATA_P7_QA_PACKAGE_ID
  }
  return false
}

/** @type {{getChatStorageRoute:()=>Promise<unknown>,getSettingsStorageRoute:()=>Promise<unknown>} | undefined} */
let nativeStorageRoute
function readLegacyNativeRoute(strict = false) {
  // Reuse Capacitor's installed native proxy when another product participant
  // has registered it; do not register a second proxy in the recovery flow.
  nativeStorageRoute ??= /** @type {{getChatStorageRoute:()=>Promise<unknown>,getSettingsStorageRoute:()=>Promise<unknown>}} */ (
    /** @type {any} */ (Capacitor).Plugins?.KanataRuntimeCapability ?? registerPlugin('KanataRuntimeCapability')
  )
  return strict ? nativeStorageRoute.getSettingsStorageRoute() : nativeStorageRoute.getChatStorageRoute()
}

/** The package name establishes identity, not the current database route.
 * Reuse the read-only native filesystem observation: a pending enrollment,
 * authoritative SQLite files, unknown state, or broken bridge never permits
 * legacy chat loading. This grants no write or SQLite authority. Web and the
 * historic exact M2 compatibility package retain their existing routes.
 * @param {unknown} identity
 * @param {()=>unknown} [readNativeRoute]
 */
export async function confirmLegacyChatStorage(identity, readNativeRoute = () => readLegacyNativeRoute()) {
  if (!isConfirmedLegacyKanataIdentity(identity)) return false
  const record = /** @type {Record<string, unknown>} */ (identity)
  if (record.platform === 'web') return true
  if (record.packageId === 'com.yubin.formyself.m2qa') return true
  if (record.packageId !== 'com.yubin.formyself') return false
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let timer
  try {
    const reply = await Promise.race([
      Promise.resolve().then(readNativeRoute),
      new Promise(resolve => { timer = setTimeout(() => resolve(null), 2500) }),
    ])
    if (!reply || typeof reply !== 'object' || Array.isArray(reply)) return false
    const route = /** @type {Record<string, unknown>} */ (reply)
    return Object.keys(route).sort().join(',') === 'packageId,state'
      && route.packageId === record.packageId && route.state === 'LEGACY'
  } catch {
    return false
  } finally {
    if (timer !== undefined) clearTimeout(timer)
  }
}

/** Cleanup is stricter than chat participant loading: a legacy recovery in
 * progress must retain the original credentials and storage artifacts.
 * @param {unknown} identity
 * @param {()=>unknown} [readNativeRoute]
 */
export function confirmLegacyMigrationStorage(identity, readNativeRoute = () => readLegacyNativeRoute(true)) {
  return confirmLegacyChatStorage(identity, readNativeRoute)
}

/**
 * Validate an explicit opt-in P7 protected chat runtime descriptor.
 * Never returns or supplies a default runtime.
 * @param {unknown} runtime
 */
function assertValidP7AdapterDescriptor(runtime) {
  if (!runtime || typeof runtime !== 'object' || Array.isArray(runtime)) {
    throw createRoutingError(INVALID_P7_PROTECTED_RUNTIME_CODE, 'P7_RUNTIME_INVALID')
  }
  const candidate = /** @type {Record<string, unknown>} */ (runtime)
  if (hasOwn(candidate, 'packageId') && candidate.packageId !== KANATA_P7_QA_PACKAGE_ID) {
    throw createRoutingError(INVALID_P7_PROTECTED_RUNTIME_CODE, 'P7_RUNTIME_PACKAGE_MISMATCH')
  }
  if (!hasOwn(candidate, 'resolve') || typeof candidate.resolve !== 'function') {
    throw createRoutingError(INVALID_P7_PROTECTED_RUNTIME_CODE, 'P7_RUNTIME_RESOLVE_MISSING')
  }
  if (!hasOwn(candidate, 'load') || typeof candidate.load !== 'function') {
    throw createRoutingError(INVALID_P7_PROTECTED_RUNTIME_CODE, 'P7_RUNTIME_LOAD_MISSING')
  }
  return /** @type {{ packageId?: string, resolve: () => Promise<any>, load: (store: any, password: string) => Promise<any> }} */ (candidate)
}

/**
 * Validate a resolved P7 runtime store before exposing it through protectedModules.
 * @param {unknown} store
 */
function assertValidP7RuntimeStore(store) {
  if (!store || typeof store !== 'object' || Array.isArray(store)) {
    throw createRoutingError(INVALID_P7_PROTECTED_RUNTIME_CODE, 'P7_STORE_INVALID')
  }
  const candidate = /** @type {Record<string, unknown>} */ (store)
  for (const method of REQUIRED_RUNTIME_METHODS) {
    if (typeof candidate[method] !== 'function') {
      throw createRoutingError(INVALID_P7_PROTECTED_RUNTIME_CODE, 'P7_STORE_METHODS_MISSING')
    }
  }
  for (const field of REQUIRED_RUNTIME_STATE_FIELDS) {
    if (!(field in candidate)) {
      throw createRoutingError(INVALID_P7_PROTECTED_RUNTIME_CODE, 'P7_STORE_STATE_MISSING')
    }
  }
  return candidate
}

/**
 * Explicit dependency-injected opt-in P7 protected chat runtime adapter builder.
 * Does not register anything globally or activate on app package alone.
 * @param {{
 *   packageId?: string,
 *   resolve: () => Promise<any>,
 *   load: (store: any, password: string) => Promise<any>,
 * }} adapter
 */
export function createKanataP7ProtectedChatAdapter(adapter) {
  const verified = assertValidP7AdapterDescriptor(adapter)
  return Object.freeze({
    packageId: KANATA_P7_QA_PACKAGE_ID,
    resolve: verified.resolve,
    load: verified.load,
  })
}

const defaultLoadLegacyChatStore = async () => (await import('../features/chat/kanataStore.js')).useKanataStore()

/**
 * Create the pre-mount protected module entry for `'chat'`.
 * Routes strictly by verified entry identity BEFORE importing `useKanataStore`.
 *
 * @param {{
 *   resolveEntryIdentity?: () => Promise<unknown>,
 *   loadLegacyChatStore?: () => Promise<any>,
 *   p7ChatRuntime?: { packageId?: string, resolve: () => Promise<any>, load: (store: any, password: string) => Promise<any> } | null,
 *   readNativeRoute?: () => unknown,
 * }} [options]
 */
export function createKanataProtectedChatModule({
  resolveEntryIdentity = resolveKanataChatEntryIdentity,
  loadLegacyChatStore = defaultLoadLegacyChatStore,
  p7ChatRuntime = null,
  readNativeRoute,
} = {}) {
  /** @type {WeakMap<object, (store: any, password: string) => Promise<any>>} */
  const resolvedLoaders = new WeakMap()

  return {
    id: 'chat',
    async resolve() {
      if (typeof resolveEntryIdentity !== 'function') {
        throw createRoutingError(KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE, 'IDENTITY_RESOLVER_UNAVAILABLE')
      }
      let identity
      try {
        identity = await resolveEntryIdentity()
      } catch {
        throw createRoutingError(KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE, 'ENTRY_IDENTITY_REJECTED')
      }

      if (isConfirmedLegacyKanataIdentity(identity)) {
        if (!await confirmLegacyChatStorage(identity, readNativeRoute)) {
          throw createRoutingError(KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE, 'LEGACY_STORAGE_NOT_ATTESTED')
        }
        const legacyStore = await loadLegacyChatStore()
        if (!legacyStore || typeof legacyStore !== 'object') {
          throw new Error('INVALID_PROTECTED_RUNTIME')
        }
        resolvedLoaders.set(legacyStore, async (target, password) => {
          // The loader can be cached across enrollment/HEAD changes. Do not
          // forward the password into the old store on stale route evidence.
          // Platform and package identity are fixed for this loaded application.
          // The independent native observation still rechecks the exact package
          // and current storage artifacts before a cached loader receives a password.
          if (!await confirmLegacyChatStorage(identity, readNativeRoute)) {
            throw createRoutingError(KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE, 'LEGACY_STORAGE_NOT_ATTESTED')
          }
          return target.load(password)
        })
        return legacyStore
      }

      if (isExactKanataP7Identity(identity)) {
        if (p7ChatRuntime === null || p7ChatRuntime === undefined) {
          const reason = typeof (/** @type {any} */ (identity)).reason === 'string' && (/** @type {any} */ (identity)).reason
            ? (/** @type {any} */ (identity)).reason
            : 'P7_QA_STORAGE_UNAVAILABLE'
          throw createRoutingError(KANATA_P7_RUNTIME_UNAVAILABLE_CODE, reason)
        }
        const verifiedAdapter = assertValidP7AdapterDescriptor(p7ChatRuntime)
        let store
        try {
          store = await verifiedAdapter.resolve()
        } catch (error) {
          if (error && typeof error === 'object' && 'code' in error && error.code === 'P7_SQLITE_AUTHORITY_UNAVAILABLE') {
            throw createRoutingError(KANATA_P7_RUNTIME_UNAVAILABLE_CODE, 'P7_SQLITE_AUTHORITY_UNAVAILABLE')
          }
          throw error
        }
        const p7Store = assertValidP7RuntimeStore(store)
        resolvedLoaders.set(p7Store, (target, password) => verifiedAdapter.load(target, password))
        return p7Store
      }

      const fallbackReason = identity && typeof identity === 'object' && 'reason' in identity && typeof identity.reason === 'string' && identity.reason
        ? identity.reason
        : 'ENTRY_IDENTITY_UNVERIFIED'
      throw createRoutingError(KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE, fallbackReason)
    },
    /**
     * @param {any} store
     * @param {string} password
     */
    load(store, password) {
      const loader = store && typeof store === 'object' ? resolvedLoaders.get(store) : undefined
      if (typeof loader !== 'function') {
        throw new Error('INVALID_PROTECTED_RUNTIME')
      }
      return loader(store, password)
    },
  }
}
