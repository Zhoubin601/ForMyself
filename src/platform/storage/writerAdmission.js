// @ts-check
// M6-03 R03-02 Unified JS Writer Admission Coordinator.
//
// Linearizable admission state machine (OPEN -> CLOSING -> CLOSED -> OPEN):
// - Every ordinary persistent write and logical batch acquires an explicit WriteLease
//   and releases it idempotently in `finally`.
// - Entering CLOSING atomically rejects all new ordinary writes while issuing an
//   internal, unforgeable drainToken (module-private WeakSet) ONLY to registered
//   drain hooks so already-accepted pending writes can settle deterministically.
// - Waiting for active leases uses deterministic promise waiters (zero polling/sleep).
// - Drain failure or timeout stays Fail-Closed (never authorizes Native GATE).
// - Reopening requires an explicit authoritative verification callback and epoch check.

export const WRITER_ADMISSION_STATE = Object.freeze({
  OPEN: 'OPEN',
  CLOSING: 'CLOSING',
  CLOSED: 'CLOSED',
})

const DEFAULT_DRAIN_TIMEOUT_MS = 15000

/**
 * @typedef {'OPEN' | 'CLOSING' | 'CLOSED'} WriterAdmissionState
 */

/**
 * @typedef {{
 *   readonly leaseId: string,
 *   readonly scope: string,
 *   readonly label: string,
 *   readonly kind: 'write' | 'batch',
 *   readonly barrierEpoch: number,
 *   readonly token: object,
 *   isReleased(): boolean,
 *   release(): void,
 * }} WriterLease
 */

/**
 * @param {string} code
 * @param {string} message
 * @param {Record<string, unknown>} [extra]
 */
function createAdmissionError(code, message, extra = {}) {
  return Object.assign(new Error(message), { code, ...extra })
}

/**
 * Create a linearizable JS Writer Admission Coordinator.
 * @param {{ defaultDrainTimeoutMs?: number }} [options]
 */
export function createWriterAdmissionCoordinator({
  defaultDrainTimeoutMs = DEFAULT_DRAIN_TIMEOUT_MS,
} = {}) {
  /** @type {WriterAdmissionState} */
  let state = WRITER_ADMISSION_STATE.OPEN
  let barrierEpoch = 0
  let leaseSeq = 0
  let lastCloseReason = ''
  /** @type {unknown} */
  let lastError = null

  /** @type {Map<string, { leaseId: string, scope: string, label: string, kind: 'write' | 'batch', barrierEpoch: number }>} */
  const activeLeases = new Map()
  /** @type {WeakSet<object>} */
  const validLeaseTokens = new WeakSet()
  /** @type {WeakSet<object>} */
  const validDrainTokens = new WeakSet()
  /** @type {WeakMap<object, { barrierEpoch: number, reason: string }>} */
  const validExclusiveTxTokens = new WeakMap()
  /** @type {object | null} */
  let activeDrainToken = null
  /** @type {object | null} */
  let activeExclusiveTxToken = null

  /** @type {Map<string, (drainToken: object) => Promise<unknown> | unknown>} */
  const drainHooks = new Map()
  /** @type {Set<() => void>} */
  const zeroWaiters = new Set()
  /** @type {Promise<{ state: WriterAdmissionState, barrierEpoch: number, drained: boolean }> | null} */
  let closingPromise = null

  const notifyZeroWaiters = () => {
    if (activeLeases.size !== 0) return
    const waiters = [...zeroWaiters]
    zeroWaiters.clear()
    for (const resolve of waiters) {
      try { resolve() } catch {}
    }
  }

  /**
   * Wait deterministically until activeLeases.size === 0 or timeoutMs expires.
   * Zero polling / zero sleep loops.
   * @param {number} timeoutMs
   * @returns {Promise<void>}
   */
  const awaitLeasesZero = timeoutMs => {
    if (activeLeases.size === 0) return Promise.resolve()
    const boundedTimeout = Math.max(1, Number(timeoutMs) || defaultDrainTimeoutMs)
    return new Promise((resolve, reject) => {
      let settled = false
      const onZero = () => {
        if (settled) return
        settled = true
        globalThis.clearTimeout(timer)
        zeroWaiters.delete(onZero)
        resolve(undefined)
      }
      const timer = globalThis.setTimeout(() => {
        if (settled) return
        settled = true
        zeroWaiters.delete(onZero)
        reject(createAdmissionError(
          'WRITER_DRAIN_TIMEOUT',
          `Timed out waiting for ${activeLeases.size} active JS writer lease(s) to drain`,
          { remainingLeases: activeLeases.size },
        ))
      }, boundedTimeout)
      zeroWaiters.add(onZero)
    })
  }

  /** @param {unknown} token */
  const isValidDrainToken = token => Boolean(
    state === WRITER_ADMISSION_STATE.CLOSING
    && token
    && typeof token === 'object'
    && token === activeDrainToken
    && validDrainTokens.has(token),
  )

  /** @param {unknown} token */
  const isValidLeaseToken = token => Boolean(
    token
    && typeof token === 'object'
    && validLeaseTokens.has(token),
  )

  /** @param {unknown} token */
  const isValidExclusiveTxToken = token => {
    if (state !== WRITER_ADMISSION_STATE.CLOSED || !token || typeof token !== 'object') {
      return false
    }
    if (token !== activeExclusiveTxToken) return false
    const meta = validExclusiveTxTokens.get(token)
    return Boolean(meta && meta.barrierEpoch === barrierEpoch)
  }

  /** @type {WeakMap<object, object>} */
  const leaseToExclusiveTx = new WeakMap()

  /** @type {WeakMap<object, Readonly<{ txnId: string, ownerId: string, epoch: number }>>} */
  const exclusiveTxNativeContexts = new WeakMap()

  /** @param {unknown} token */
  const isAuthorizedForClosedTx = token => {
    if (isValidExclusiveTxToken(token)) return true
    if (token && typeof token === 'object' && validLeaseTokens.has(token)) {
      const parentTx = leaseToExclusiveTx.get(token)
      return isValidExclusiveTxToken(parentTx)
    }
    return false
  }

  /**
   * Extract a private token from either a WriterLease object or raw token object.
   * Plain flags like `{ recovering: true }` are NEVER accepted.
   * @param {unknown} leaseOrToken
   */
  const extractToken = leaseOrToken => {
    if (!leaseOrToken || typeof leaseOrToken !== 'object') return null
    if ('token' in leaseOrToken && leaseOrToken.token && typeof leaseOrToken.token === 'object') {
      return leaseOrToken.token
    }
    return leaseOrToken
  }

  /**
   * Resolve the bound Native exclusive transaction context ({ txnId, ownerId, epoch })
   * for a valid exclusive transaction token or a lease derived from it.
   * @param {unknown} leaseOrToken
   * @returns {Readonly<{ txnId: string, ownerId: string, epoch: number }> | null}
   */
  const getExclusiveNativeTxContext = leaseOrToken => {
    const raw = extractToken(leaseOrToken)
    if (!raw) return null
    if (isValidExclusiveTxToken(raw)) {
      return exclusiveTxNativeContexts.get(raw) || null
    }
    if (validLeaseTokens.has(raw)) {
      const parentTx = leaseToExclusiveTx.get(raw)
      if (parentTx && isValidExclusiveTxToken(parentTx)) {
        return exclusiveTxNativeContexts.get(parentTx) || null
      }
    }
    return null
  }

  /**
   * Resolve the currently active exclusive transaction's Native context when admission is CLOSED.
   * Used by batch file adapters invoked inside an already-verified withBatchLease(exclusiveTx).
   * @returns {Readonly<{ txnId: string, ownerId: string, epoch: number }> | null}
   */
  const getActiveExclusiveNativeTxContext = () => {
    if (!activeExclusiveTxToken || !isValidExclusiveTxToken(activeExclusiveTxToken)) return null
    return exclusiveTxNativeContexts.get(activeExclusiveTxToken) || null
  }

  /**
   * Acquire a WriteLease or BatchLease.
   * - OPEN: always granted.
   * - CLOSING: granted ONLY for the current private drainToken or an already-active parent lease token.
   * - CLOSED: strictly rejected for all callers (Fail-Closed).
   * @param {{ scope?: string, label?: string, kind?: 'write' | 'batch', token?: unknown }} [options]
   * @returns {WriterLease}
   */
  const acquireLease = ({
    scope = 'ordinary',
    label = '',
    kind = 'write',
    token = null,
  } = {}) => {
    const resolvedToken = extractToken(token)
    /** @type {object | null} */
    let boundExclusiveTx = null
    if (state === WRITER_ADMISSION_STATE.CLOSED) {
      if (!isAuthorizedForClosedTx(resolvedToken)) {
        throw createAdmissionError(
          'WRITER_ADMISSION_CLOSED',
          `Ordinary write blocked (${scope}${label ? `:${label}` : ''}): JS writer admission is CLOSED`,
          { admissionState: state, scope, label },
        )
      }
      boundExclusiveTx = isValidExclusiveTxToken(resolvedToken)
        ? resolvedToken
        : (resolvedToken ? leaseToExclusiveTx.get(resolvedToken) || null : null)
    }
    if (state === WRITER_ADMISSION_STATE.CLOSING) {
      const authorizedForDrain = isValidDrainToken(resolvedToken) || isValidLeaseToken(resolvedToken)
      if (!authorizedForDrain) {
        throw createAdmissionError(
          'WRITER_ADMISSION_CLOSED',
          `New ordinary write blocked (${scope}${label ? `:${label}` : ''}): JS writer admission is CLOSING`,
          { admissionState: state, scope, label },
        )
      }
    }

    const leaseId = `js-lease-${++leaseSeq}`
    const acquiredEpoch = barrierEpoch
    const leaseToken = Object.freeze({ __writerLeaseId: leaseId })
    validLeaseTokens.add(leaseToken)
    if (boundExclusiveTx) {
      leaseToExclusiveTx.set(leaseToken, boundExclusiveTx)
    }
    activeLeases.set(leaseId, {
      leaseId,
      scope,
      label,
      kind,
      barrierEpoch: acquiredEpoch,
    })

    let released = false
    /** @type {WriterLease} */
    const lease = Object.freeze({
      leaseId,
      scope,
      label,
      kind,
      barrierEpoch: acquiredEpoch,
      token: leaseToken,
      isReleased: () => released,
      release() {
        if (released) return
        released = true
        validLeaseTokens.delete(leaseToken)
        leaseToExclusiveTx.delete(leaseToken)
        activeLeases.delete(leaseId)
        if (activeLeases.size === 0) {
          notifyZeroWaiters()
        }
      },
    })
    return lease
  }

  /**
   * Execute an async write operation protected by a WriteLease, always releasing in finally.
   * @template T
   * @param {{ scope?: string, label?: string, token?: unknown }} meta
   * @param {(lease: WriterLease) => Promise<T> | T} fn
   * @returns {Promise<T>}
   */
  const withWriteLease = async (meta, fn) => {
    const lease = acquireLease({ ...meta, kind: 'write' })
    try {
      return await fn(lease)
    } finally {
      lease.release()
    }
  }

  /**
   * Execute a multi-step logical write batch protected by a BatchLease, always releasing in finally.
   * Sub-writes inside `fn` may pass `lease` so an already-accepted batch completes during CLOSING.
   * @template T
   * @param {{ scope?: string, label?: string, token?: unknown }} meta
   * @param {(lease: WriterLease) => Promise<T> | T} fn
   * @returns {Promise<T>}
   */
  const withBatchLease = async (meta, fn) => {
    const lease = acquireLease({ ...meta, kind: 'batch' })
    try {
      return await fn(lease)
    } finally {
      lease.release()
    }
  }

  /**
   * Register an internal pending-queue drain hook executed during CLOSING with a private drainToken.
   * @param {string} id
   * @param {(drainToken: object) => Promise<unknown> | unknown} hook
   */
  const registerDrainHook = (id, hook) => {
    if (!id || typeof hook !== 'function') {
      throw createAdmissionError('INVALID_DRAIN_HOOK', 'Drain hook requires non-empty id and function')
    }
    drainHooks.set(id, hook)
    let active = true
    return () => {
      if (!active) return
      active = false
      if (drainHooks.get(id) === hook) {
        drainHooks.delete(id)
      }
    }
  }

  /**
   * Atomically close ordinary write admission (OPEN -> CLOSING), drain all previously accepted
   * pending queues via private drainToken, wait deterministically until all active leases reach 0,
   * and enter CLOSED. Idempotent for concurrent or repeated invocations.
   *
   * Fail-Closed: if any drain hook fails or lease drain times out, transitions to CLOSED
   * (never reopens automatically) and rejects so Native GATE is NOT created.
   *
   * @param {{
   *   reason?: string,
   *   timeoutMs?: number,
   *   extraDrainHooks?: Array<(drainToken: object) => Promise<unknown> | unknown>,
   * }} [options]
   */
  const closeAndDrain = ({
    reason = 'restore',
    timeoutMs = defaultDrainTimeoutMs,
    extraDrainHooks = [],
  } = {}) => {
    if (state === WRITER_ADMISSION_STATE.CLOSED) {
      // Unconditionally bump barrierEpoch even when already CLOSED so any concurrent
      // reopenAfterVerifiedReady() observing a prior epoch cannot flip CLOSED -> OPEN (BLOCKER-4).
      barrierEpoch += 1
      lastCloseReason = reason
      if (activeExclusiveTxToken) {
        validExclusiveTxTokens.delete(activeExclusiveTxToken)
        activeExclusiveTxToken = null
      }
      if (activeLeases.size === 0) {
        return Promise.resolve({
          state: WRITER_ADMISSION_STATE.CLOSED,
          barrierEpoch,
          drained: true,
        })
      }
      // Never regress CLOSED -> CLOSING or mint new drainTokens when already Fail-Closed.
      return awaitLeasesZero(timeoutMs).then(() => ({
        state: WRITER_ADMISSION_STATE.CLOSED,
        barrierEpoch,
        drained: true,
      }))
    }
    if (closingPromise) {
      return closingPromise
    }

    state = WRITER_ADMISSION_STATE.CLOSING
    barrierEpoch += 1
    lastCloseReason = reason
    lastError = null
    const myEpoch = barrierEpoch
    const drainToken = Object.freeze({ __drainEpoch: myEpoch })
    activeDrainToken = drainToken
    validDrainTokens.add(drainToken)

    const run = (async () => {
      /** @type {unknown} */
      let firstHookError = null
      try {
        const hooks = [...drainHooks.values(), ...extraDrainHooks.filter(fn => typeof fn === 'function')]
        const hookResults = await Promise.allSettled(
          hooks.map(hook => Promise.resolve().then(() => hook(drainToken))),
        )
        for (const result of hookResults) {
          if (result.status === 'rejected' && firstHookError === null) {
            firstHookError = result.reason
          }
        }
        // Always wait deterministically for in-flight leases to settle before leaving CLOSING.
        await awaitLeasesZero(timeoutMs)
        if (firstHookError !== null) {
          lastError = firstHookError
          state = WRITER_ADMISSION_STATE.CLOSED
          throw firstHookError
        }
        if (activeLeases.size > 0) {
          const err = createAdmissionError(
            'WRITER_DRAIN_INCOMPLETE',
            `Expected 0 active JS leases after drain, found ${activeLeases.size}`,
            { remainingLeases: activeLeases.size },
          )
          lastError = err
          state = WRITER_ADMISSION_STATE.CLOSED
          throw err
        }
        state = WRITER_ADMISSION_STATE.CLOSED
        return {
          state: WRITER_ADMISSION_STATE.CLOSED,
          barrierEpoch: myEpoch,
          drained: true,
        }
      } catch (error) {
        lastError = error
        // Strict Fail-Closed: never reopen on drain timeout or flush error.
        state = WRITER_ADMISSION_STATE.CLOSED
        throw error
      } finally {
        validDrainTokens.delete(drainToken)
        if (activeDrainToken === drainToken) {
          activeDrainToken = null
        }
        closingPromise = null
      }
    })()

    closingPromise = run
    return run
  }

  /**
   * Immediately force admission CLOSED (e.g. cold-start authoritative probe detected pending recovery).
   * @param {string} [reason]
   */
  const markClosed = (reason = 'authoritative_blocked') => {
    state = WRITER_ADMISSION_STATE.CLOSED
    barrierEpoch += 1
    lastCloseReason = reason
    if (activeDrainToken) {
      validDrainTokens.delete(activeDrainToken)
      activeDrainToken = null
    }
    if (activeExclusiveTxToken) {
      validExclusiveTxTokens.delete(activeExclusiveTxToken)
      activeExclusiveTxToken = null
    }
  }

  /**
   * Issue an unforgeable single-transaction token bound to the current CLOSED barrierEpoch.
   * Only callable when admission is CLOSED and drained (0 active leases). Ordinary writes
   * without this private token continue to fail closed with WRITER_ADMISSION_CLOSED.
   * @param {string} [reason]
   */
  const issueExclusiveTxToken = (reason = 'exclusive_tx') => {
    if (state !== WRITER_ADMISSION_STATE.CLOSED || activeLeases.size > 0) {
      throw createAdmissionError(
        'WRITER_ADMISSION_NOT_CLOSED_DRAINED',
        'Exclusive transaction token requires CLOSED drained writer admission',
        { admissionState: state, activeLeases: activeLeases.size },
      )
    }
    if (activeExclusiveTxToken) {
      throw createAdmissionError(
        'WRITER_EXCLUSIVE_TX_ACTIVE',
        'An exclusive transaction token is already active',
        { admissionState: state },
      )
    }
    const txEpoch = barrierEpoch
    const token = Object.freeze({ __exclusiveTxEpoch: txEpoch, reason })
    validExclusiveTxTokens.set(token, { barrierEpoch: txEpoch, reason })
    activeExclusiveTxToken = token
    let revoked = false
    return Object.freeze({
      token,
      barrierEpoch: txEpoch,
      reason,
      isRevoked: () => revoked || !isValidExclusiveTxToken(token),
      /** @param {{ txnId: string, ownerId: string, epoch: number } | null} nativeCtx */
      bindNativeTxContext(nativeCtx) {
        if (revoked || !isValidExclusiveTxToken(token)) {
          throw createAdmissionError('WRITER_EXCLUSIVE_TX_REVOKED', 'Cannot bind native context to revoked exclusive tx')
        }
        if (!nativeCtx) {
          exclusiveTxNativeContexts.delete(token)
          return
        }
        exclusiveTxNativeContexts.set(token, Object.freeze({
          txnId: String(nativeCtx.txnId || ''),
          ownerId: String(nativeCtx.ownerId || ''),
          epoch: Number(nativeCtx.epoch || 0),
        }))
      },
      revoke() {
        if (revoked) return
        revoked = true
        validExclusiveTxTokens.delete(token)
        exclusiveTxNativeContexts.delete(token)
        if (activeExclusiveTxToken === token) {
          activeExclusiveTxToken = null
        }
      },
    })
  }

  /**
   * Reopen admission (CLOSED -> OPEN) ONLY after an authoritative verification callback confirms
   * the durable state is READY / FINALIZED with valid routing AND no concurrent close happened.
   * @param {() => Promise<boolean | { allowed: boolean, reason?: string }> | boolean | { allowed: boolean, reason?: string }} verifyAuthoritativeReady
   */
  const reopenAfterVerifiedReady = async verifyAuthoritativeReady => {
    if (typeof verifyAuthoritativeReady !== 'function') {
      throw createAdmissionError('AUTHORITATIVE_VERIFY_REQUIRED', 'Reopening requires authoritative verification')
    }
    if (state === WRITER_ADMISSION_STATE.OPEN) {
      return { reopened: true, state, barrierEpoch, reason: 'ALREADY_OPEN' }
    }
    if (activeExclusiveTxToken !== null) {
      return { reopened: false, state, barrierEpoch, reason: 'EXCLUSIVE_TX_ACTIVE' }
    }
    if (state !== WRITER_ADMISSION_STATE.CLOSED || activeLeases.size > 0) {
      return { reopened: false, state, barrierEpoch, reason: 'NOT_DRAINED_CLOSED' }
    }
    const observedEpoch = barrierEpoch
    let verdict
    try {
      verdict = await verifyAuthoritativeReady()
    } catch (error) {
      lastError = error
      return { reopened: false, state, barrierEpoch, reason: 'AUTHORITATIVE_VERIFY_ERROR' }
    }
    const allowed = verdict === true
      || (Boolean(verdict) && typeof verdict === 'object' && /** @type {{ allowed?: boolean }} */ (verdict).allowed === true)
    if (!allowed) {
      const reason = (verdict && typeof verdict === 'object' && typeof /** @type {{ reason?: unknown }} */ (verdict).reason === 'string')
        ? /** @type {{ reason: string }} */ (verdict).reason
        : 'AUTHORITATIVE_NOT_READY'
      return { reopened: false, state, barrierEpoch, reason }
    }
    if (barrierEpoch !== observedEpoch || state !== WRITER_ADMISSION_STATE.CLOSED || activeLeases.size > 0 || activeExclusiveTxToken !== null) {
      return { reopened: false, state, barrierEpoch, reason: 'EPOCH_CHANGED_DURING_VERIFY' }
    }
    state = WRITER_ADMISSION_STATE.OPEN
    barrierEpoch += 1
    lastError = null
    lastCloseReason = ''
    return { reopened: true, state, barrierEpoch, reason: 'VERIFIED_READY' }
  }

  return Object.freeze({
    getState: () => state,
    isOpen: () => state === WRITER_ADMISSION_STATE.OPEN,
    getBarrierEpoch: () => barrierEpoch,
    getActiveLeaseCount: () => activeLeases.size,
    getActiveLeaseSnapshots: () => Object.freeze([...activeLeases.values()].map(item => Object.freeze({ ...item }))),
    getLastCloseReason: () => lastCloseReason,
    getLastError: () => lastError,
    isValidDrainToken,
    isValidLeaseToken,
    isValidExclusiveTxToken,
    getExclusiveNativeTxContext,
    getActiveExclusiveNativeTxContext,
    acquireLease,
    withWriteLease,
    withBatchLease,
    registerDrainHook,
    closeAndDrain,
    markClosed,
    issueExclusiveTxToken,
    reopenAfterVerifiedReady,
  })
}

export const writerAdmission = createWriterAdmissionCoordinator()
