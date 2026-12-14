// @ts-check
import { registerPlugin } from '@capacitor/core'
import { resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'
import { isExactKanataP7Identity } from './kanataP7ProtectedChatRuntime.js'
import { deriveKanataSqliteKek } from '../platform/security/kanataSqliteKek.js'

export const KANATA_P7_FIRST_INSTALL_PLUGIN_NAME = 'KanataP7FirstInstall'

export const KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE = 'KANATA_P7_FIRST_INSTALL_UNAVAILABLE'
export const KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE = 'KANATA_P7_FIRST_INSTALL_INVALID_INPUT'
export const KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE = 'KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR'
export const KANATA_P7_FIRST_INSTALL_ABORTED_CODE = 'KANATA_P7_FIRST_INSTALL_ABORTED'
export const KANATA_P7_FIRST_INSTALL_STALE_CODE = 'KANATA_P7_FIRST_INSTALL_STALE'
export const KANATA_P7_FIRST_INSTALL_FAILED_CODE = 'KANATA_P7_FIRST_INSTALL_FAILED'

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const NIL_UUID = '00000000-0000-0000-0000-000000000000'
const CANONICAL_16_BYTE_BASE64_PATTERN = /^[A-Za-z0-9+/]{22}==$/
const KEK_BYTE_LENGTH = 32

/** @type {WeakSet<Error>} */
const normalizedErrors = new WeakSet()

/**
 * @typedef {{
 *   status: (options: { nonce: string }) => Promise<{ nonce: string, eligible: boolean }>,
 *   begin: (options: { nonce: string }) => Promise<{ nonce: string, token: string, salt: string }>,
 *   commit: (options: { token: string, kek: string }) => Promise<{ initialized: true }>,
 *   cancel: (options: { token: string }) => Promise<{ cancelled: boolean }>,
 * }} KanataP7FirstInstallPlugin
 */

/** @type {KanataP7FirstInstallPlugin} */
export const KanataP7FirstInstall = registerPlugin(KANATA_P7_FIRST_INSTALL_PLUGIN_NAME)

/**
 * @param {string} code
 * @param {string} reason
 * @returns {Error & { code: string, reason: string }}
 */
function createFirstInstallError(code, reason) {
  const error = Object.assign(new Error(code), { code, reason })
  normalizedErrors.add(error)
  return error
}

/**
 * @returns {Error & { code: string, reason: string }}
 */
function createAbortError() {
  const error = Object.assign(new Error(KANATA_P7_FIRST_INSTALL_ABORTED_CODE), {
    code: KANATA_P7_FIRST_INSTALL_ABORTED_CODE,
    reason: 'ABORTED',
  })
  error.name = 'AbortError'
  normalizedErrors.add(error)
  return error
}

/**
 * @param {unknown} error
 * @returns {boolean}
 */
function isNormalizedAbortError(error) {
  return error instanceof Error
    && normalizedErrors.has(error)
    && /** @type {Error & { code?: string }} */ (error).code === KANATA_P7_FIRST_INSTALL_ABORTED_CODE
}

/**
 * @param {unknown} value
 * @returns {value is Record<string, unknown>}
 */
function isPlainObject(value) {
  return Boolean(value && typeof value === 'object' && !Array.isArray(value))
}

/**
 * @param {unknown} value
 * @param {string} key
 * @returns {boolean}
 */
function hasOwn(value, key) {
  return Boolean(value && typeof value === 'object' && Object.prototype.hasOwnProperty.call(value, key))
}

/**
 * @param {unknown} value
 * @returns {value is string}
 */
function isValidTokenUuid(value) {
  return typeof value === 'string'
    && UUID_PATTERN.test(value)
    && value.toLowerCase() !== NIL_UUID
}

/**
 * @param {unknown} value
 * @returns {value is string}
 */
function isCanonical16ByteBase64(value) {
  if (typeof value !== 'string' || !CANONICAL_16_BYTE_BASE64_PATTERN.test(value)) {
    return false
  }
  try {
    const decoded = atob(value)
    return decoded.length === 16 && btoa(decoded) === value
  } catch {
    return false
  }
}

/**
 * @param {unknown} signal
 * @returns {signal is AbortSignal}
 */
function isValidAbortSignal(signal) {
  return Boolean(
    signal
      && typeof signal === 'object'
      && typeof (/** @type {AbortSignal} */ (signal)).aborted === 'boolean'
      && typeof (/** @type {AbortSignal} */ (signal)).addEventListener === 'function'
      && typeof (/** @type {AbortSignal} */ (signal)).removeEventListener === 'function',
  )
}

/**
 * @param {Uint8Array} bytes
 * @returns {string}
 */
function uint8ArrayToLowerHex(bytes) {
  let hex = ''
  for (let i = 0; i < bytes.length; i++) {
    hex += bytes[i].toString(16).padStart(2, '0')
  }
  return hex
}

/**
 * @returns {string}
 */
function defaultCreateNonce() {
  const cryptoApi = globalThis.crypto
  if (cryptoApi && typeof cryptoApi.randomUUID === 'function') {
    return cryptoApi.randomUUID()
  }
  if (cryptoApi && typeof cryptoApi.getRandomValues === 'function') {
    const bytes = new Uint8Array(16)
    cryptoApi.getRandomValues(bytes)
    return uint8ArrayToLowerHex(bytes)
  }
  throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'CRYPTO_UNAVAILABLE')
}

/**
 * @param {() => string} createNonce
 * @returns {string}
 */
function createValidatedNonce(createNonce) {
  if (typeof createNonce !== 'function') {
    throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'NONCE_GENERATOR_UNAVAILABLE')
  }
  let nonce
  try {
    nonce = createNonce()
  } catch (error) {
    if (error instanceof Error && normalizedErrors.has(error)) {
      throw error
    }
    throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_FAILED_CODE, 'NONCE_GENERATION_FAILED')
  }
  if (typeof nonce !== 'string' || nonce.length === 0) {
    throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_FAILED_CODE, 'NONCE_INVALID')
  }
  return nonce
}

/**
 * @param {() => void} assertCurrent
 */
function checkAssertCurrent(assertCurrent) {
  try {
    assertCurrent()
  } catch {
    throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_STALE_CODE, 'ASSERT_CURRENT_FAILED')
  }
}

/**
 * Create the P7 Android isolated SQLite first-install coordinator.
 *
 * @param {{
 *   plugin?: Partial<KanataP7FirstInstallPlugin>,
 *   resolveEntryIdentity?: () => Promise<unknown>,
 *   isExactP7Identity?: (identity: unknown) => boolean,
 *   deriveKek?: (password: string, salt: string) => Promise<Uint8Array>,
 *   createNonce?: () => string,
 * }} [options]
 * @returns {{
 *   eligible: () => Promise<boolean>,
 *   initialize: (password: string, assertCurrent: () => void, signal?: AbortSignal) => Promise<{ initialized: true }>,
 * }}
 */
export function createKanataP7FirstInstall({
  plugin = KanataP7FirstInstall,
  resolveEntryIdentity = resolveKanataChatEntryIdentity,
  isExactP7Identity = isExactKanataP7Identity,
  deriveKek = deriveKanataSqliteKek,
  createNonce = defaultCreateNonce,
} = {}) {
  /**
   * @returns {Promise<unknown>}
   */
  async function verifyIdentityStep() {
    if (typeof resolveEntryIdentity !== 'function' || typeof isExactP7Identity !== 'function') {
      throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'IDENTITY_RESOLVER_UNAVAILABLE')
    }
    try {
      return await resolveEntryIdentity()
    } catch {
      throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'ENTRY_IDENTITY_REJECTED')
    }
  }

  return {
    async eligible() {
      const identity = await verifyIdentityStep()
      if (!isExactP7Identity(identity)) {
        return false
      }
      if (!plugin || typeof plugin.status !== 'function') {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'PLUGIN_STATUS_UNAVAILABLE')
      }
      const nonce = createValidatedNonce(createNonce)
      /** @type {unknown} */
      let response
      try {
        response = await plugin.status({ nonce })
      } catch {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_FAILED_CODE, 'STATUS_FAILED')
      }
      if (!isPlainObject(response)) {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'STATUS_RESPONSE_INVALID')
      }
      if (!hasOwn(response, 'nonce') || response.nonce !== nonce) {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'STATUS_NONCE_MISMATCH')
      }
      if (!hasOwn(response, 'eligible') || typeof response.eligible !== 'boolean') {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'STATUS_ELIGIBLE_INVALID')
      }
      return response.eligible
    },

    /**
     * @param {string} password
     * @param {() => void} assertCurrent
     * @param {AbortSignal} [signal]
     * @returns {Promise<{ initialized: true }>}
     */
    async initialize(password, assertCurrent, signal) {
      if (typeof password !== 'string' || password.length === 0) {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE, 'INVALID_PASSWORD')
      }
      if (typeof assertCurrent !== 'function') {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE, 'INVALID_ASSERT_CURRENT')
      }
      if (signal !== undefined && signal !== null && !isValidAbortSignal(signal)) {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE, 'INVALID_ABORT_SIGNAL')
      }

      checkAssertCurrent(assertCurrent)
      if (signal?.aborted) {
        throw createAbortError()
      }

      if (
        !plugin
        || typeof plugin.begin !== 'function'
        || typeof plugin.commit !== 'function'
        || typeof plugin.cancel !== 'function'
      ) {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'PLUGIN_UNAVAILABLE')
      }
      if (typeof deriveKek !== 'function') {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'KDF_UNAVAILABLE')
      }

      /** @type {unknown} */
      let identity
      try {
        identity = await verifyIdentityStep()
      } catch (error) {
        if (signal?.aborted) {
          throw createAbortError()
        }
        checkAssertCurrent(assertCurrent)
        throw error
      }
      checkAssertCurrent(assertCurrent)
      if (signal?.aborted) {
        throw createAbortError()
      }
      if (!isExactP7Identity(identity)) {
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE, 'P7_IDENTITY_REQUIRED')
      }

      const beginNonce = createValidatedNonce(createNonce)
      /** @type {unknown} */
      let beginResult
      try {
        beginResult = await plugin.begin({ nonce: beginNonce })
      } catch {
        if (signal?.aborted) {
          throw createAbortError()
        }
        checkAssertCurrent(assertCurrent)
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_FAILED_CODE, 'BEGIN_FAILED')
      }

      if (!isPlainObject(beginResult)) {
        if (signal?.aborted) {
          throw createAbortError()
        }
        checkAssertCurrent(assertCurrent)
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'BEGIN_RESPONSE_INVALID')
      }
      if (!hasOwn(beginResult, 'nonce') || beginResult.nonce !== beginNonce) {
        if (signal?.aborted) {
          throw createAbortError()
        }
        checkAssertCurrent(assertCurrent)
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'BEGIN_NONCE_MISMATCH')
      }
      if (!hasOwn(beginResult, 'token') || !isValidTokenUuid(beginResult.token)) {
        if (signal?.aborted) {
          throw createAbortError()
        }
        checkAssertCurrent(assertCurrent)
        throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'BEGIN_TOKEN_INVALID')
      }

      const token = beginResult.token
      const cancelFn = plugin.cancel.bind(plugin)
      const commitFn = plugin.commit.bind(plugin)

      let aborted = false
      let committed = false
      /** @type {Promise<unknown> | null} */
      let cancelPromise = null
      /** @type {((reason?: unknown) => void) | null} */
      let rejectAbort = null
      /** @type {Promise<never> | null} */
      const abortPromise = signal
        ? new Promise((_, reject) => {
            rejectAbort = reject
          })
        : null

      const bestEffortCancel = () => {
        if (cancelPromise) {
          return cancelPromise
        }
        try {
          cancelPromise = Promise.resolve(cancelFn({ token })).catch(() => undefined)
        } catch {
          cancelPromise = Promise.resolve()
        }
        return cancelPromise
      }

      /** @type {(() => void) | null} */
      const onAbort = signal
        ? () => {
            aborted = true
            bestEffortCancel()
            if (rejectAbort) {
              rejectAbort(createAbortError())
            }
          }
        : null

      /**
       * @template T
       * @param {Promise<T>} targetPromise
       * @returns {Promise<T>}
       */
      const raceWithAbort = (targetPromise) => {
        if (!abortPromise) {
          return targetPromise
        }
        if (aborted || signal?.aborted) {
          Promise.resolve(targetPromise).catch(() => undefined)
          return Promise.reject(createAbortError())
        }
        const guardedTarget = Promise.resolve(targetPromise)
        guardedTarget.catch(() => undefined)
        return Promise.race([guardedTarget, abortPromise])
      }

      /** @type {Uint8Array | null} */
      let derivedKek = null

      try {
        if (signal && onAbort) {
          signal.addEventListener('abort', onAbort, { once: true })
          if (signal.aborted) {
            aborted = true
            await bestEffortCancel()
            throw createAbortError()
          }
        }

        try {
          checkAssertCurrent(assertCurrent)
        } catch (error) {
          await bestEffortCancel()
          throw error
        }

        if (!hasOwn(beginResult, 'salt') || !isCanonical16ByteBase64(beginResult.salt)) {
          await bestEffortCancel()
          throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'BEGIN_SALT_INVALID')
        }
        const salt = beginResult.salt

        const derivePromise = Promise.resolve().then(() => {
          if (signal?.aborted) throw createAbortError()
          let secret = password
          password = ''
          try { return deriveKek(secret, salt) } finally { secret = '' }
        })
        derivePromise.then(
          (value) => {
            if (value instanceof Uint8Array) {
              if (aborted) {
                value.fill(0)
              }
            }
          },
          () => undefined,
        )

        /** @type {unknown} */
        let rawDerived
        try {
          rawDerived = await raceWithAbort(derivePromise)
        } catch (error) {
          await bestEffortCancel()
          if (aborted || signal?.aborted || isNormalizedAbortError(error)) {
            throw createAbortError()
          }
          checkAssertCurrent(assertCurrent)
          throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_FAILED_CODE, 'KDF_FAILED')
        }

        if (rawDerived instanceof Uint8Array) {
          derivedKek = rawDerived
        }

        if (aborted || signal?.aborted) {
          await bestEffortCancel()
          throw createAbortError()
        }

        try {
          checkAssertCurrent(assertCurrent)
        } catch (error) {
          await bestEffortCancel()
          throw error
        }

        if (
          !(rawDerived instanceof Uint8Array)
          || rawDerived.byteLength !== KEK_BYTE_LENGTH
          || rawDerived.length !== KEK_BYTE_LENGTH
        ) {
          await bestEffortCancel()
          throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_FAILED_CODE, 'KDF_OUTPUT_INVALID')
        }

        const kekHex = uint8ArrayToLowerHex(rawDerived)
        rawDerived.fill(0)

        if (aborted || signal?.aborted) {
          await bestEffortCancel()
          throw createAbortError()
        }

        /** @type {unknown} */
        let commitResult
        try {
          commitResult = await raceWithAbort(Promise.resolve().then(() => {
            if (signal?.aborted) throw createAbortError()
            return commitFn({ token, kek: kekHex })
          }))
        } catch (error) {
          if (aborted || signal?.aborted || isNormalizedAbortError(error)) {
            await bestEffortCancel()
            throw createAbortError()
          }
          checkAssertCurrent(assertCurrent)
          throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_FAILED_CODE, 'COMMIT_FAILED')
        }

        checkAssertCurrent(assertCurrent)

        if (aborted || signal?.aborted) {
          await bestEffortCancel()
          throw createAbortError()
        }

        if (!isPlainObject(commitResult) || !hasOwn(commitResult, 'initialized') || commitResult.initialized !== true) {
          throw createFirstInstallError(KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE, 'COMMIT_RESPONSE_INVALID')
        }

        committed = true
        return { initialized: true }
      } finally {
        password = ''
        if (!committed) void bestEffortCancel()
        if (derivedKek) {
          derivedKek.fill(0)
        }
        if (signal && onAbort) {
          signal.removeEventListener('abort', onAbort)
        }
        rejectAbort = null
      }
    },
  }
}
