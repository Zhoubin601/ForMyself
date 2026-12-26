import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, reactive } from 'vue'
import { webcrypto } from 'node:crypto'

const driverMock = vi.hoisted(() => {
  /** @type {Array<{ open: any, release: any, lastContext: any }>} */
  const instances = []
  let nextOpenImpl = null
  let nextReleaseImpl = null
  const createDriver = vi.fn(() => {
    const record = {
      lastContext: null,
      open: vi.fn(async (context, options) => {
        record.lastContext = context
        if (nextOpenImpl) {
          const fn = nextOpenImpl
          nextOpenImpl = null
          return fn(context, options, record)
        }
        return {
          transaction: vi.fn(async work => work({
            query: vi.fn(async () => []),
            execute: vi.fn(async () => ({ affectedRows: 1 })),
          })),
          health: vi.fn(async () => ({
            cipher: 'SQLCipher 4.17.0',
            journalMode: 'wal',
            synchronous: 2,
            foreignKeys: 1,
            cacheSize: -2048,
            checkpoint: 1000,
            busyTimeout: 5000,
          })),
        }
      }),
      release: vi.fn(async () => {
        if (nextReleaseImpl) {
          const fn = nextReleaseImpl
          nextReleaseImpl = null
          return fn(record)
        }
      }),
    }
    instances.push(record)
    return record
  })
  return {
    instances,
    createDriver,
    setNextOpen(fn) { nextOpenImpl = fn },
    setNextRelease(fn) { nextReleaseImpl = fn },
    reset() {
      instances.length = 0
      nextOpenImpl = null
      nextReleaseImpl = null
      createDriver.mockClear()
    },
  }
})

const appMock = vi.hoisted(() => {
  /** @type {((event: { isActive: boolean }) => void) | null} */
  let stateListener = null
  const remove = vi.fn(async () => {
    stateListener = null
  })
  const addListener = vi.fn(async (event, listener) => {
    if (event === 'appStateChange') stateListener = listener
    return { remove }
  })
  return {
    addListener,
    remove,
    emitAppState(isActive) {
      stateListener?.({ isActive })
    },
    reset() {
      stateListener = null
      addListener.mockClear()
      remove.mockClear()
    },
  }
})

vi.mock('@capacitor/app', () => ({
  App: {
    addListener: appMock.addListener,
  },
}))

vi.mock('../src/platform/storage/androidKanataSqliteDriver.js', () => ({
  createAndroidKanataSqliteDriver: driverMock.createDriver,
}))

import { createKanataSqliteCandidate } from '../src/application/kanataSqliteCandidate.js'
import { restoreState } from '../src/platform/storage/restoreState.js'
import { KanataSchemaError } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { beginNativeActivityGuard, resetNativeActivityGuard } from '../src/services/nativeActivityGuard.js'

const VALID_SALT = 'MDEyMzQ1Njc4OWFiY2RlZg=='

function createOperation(overrides = {}) {
  return {
    transaction: vi.fn(async work => work({
      query: vi.fn(async () => []),
      execute: vi.fn(async () => ({ affectedRows: 1 })),
    })),
    health: vi.fn(async () => ({
      cipher: 'SQLCipher 4.17.0',
      journalMode: 'wal',
      synchronous: 2,
      foreignKeys: 1,
      cacheSize: -2048,
      checkpoint: 1000,
      busyTimeout: 5000,
    })),
    ...overrides,
  }
}

describe('Kanata P7 candidate protected-module session load slice', () => {
  /** @type {Array<ReturnType<typeof createKanataSqliteCandidate>>} */
  const created = []

  function makeCandidate({ reactiveAuth = true, ...overrides } = {}) {
    const auth = reactiveAuth
      ? reactive({ sessionRevision: 1, isLocked: false })
      : { sessionRevision: 1, isLocked: false }
    const access = {
      runOperation: vi.fn(async (_modules, action) => action('synthetic-run-pwd', auth.sessionRevision)),
      ensureModule: vi.fn(async () => true),
    }
    const candidate = createKanataSqliteCandidate({
      syntheticOnly: true,
      access,
      auth,
      ...overrides,
    })
    created.push(candidate)
    const driver = driverMock.instances.at(-1)
    return { candidate, auth, access, driver }
  }

  beforeEach(() => {
    vi.stubGlobal('crypto', webcrypto)
    Object.assign(restoreState, { blocked: false, busy: false, message: '', syncError: '' })
    resetNativeActivityGuard()
    driverMock.reset()
    appMock.reset()
  })

  afterEach(async () => {
    while (created.length) {
      const candidate = created.pop()
      await candidate?.dispose()
    }
    Object.assign(restoreState, { blocked: false, busy: false, message: '', syncError: '' })
    resetNativeActivityGuard()
    vi.unstubAllGlobals()
  })

  it('exposes no load surface without explicit opt-in and preserves M2 run() semantics', async () => {
    const defaultInstance = makeCandidate()
    const falseOptIn = makeCandidate({ p7ProtectedModuleLoad: false })
    const stringOptIn = makeCandidate({ p7ProtectedModuleLoad: /** @type {any} */ ('true') })

    for (const { candidate } of [defaultInstance, falseOptIn, stringOptIn]) {
      expect('loadSession' in candidate).toBe(false)
      expect(candidate.loadSession).toBeUndefined()
    }

    const op = createOperation()
    driverMock.setNextOpen(async (_ctx, options) => {
      expect(options).toEqual({ create: true })
      return op
    })
    const createdResult = await defaultInstance.candidate.run({ create: true }, async leased => {
      await leased.health()
      return 'created-ok'
    })
    expect(createdResult).toBe('created-ok')
    expect(defaultInstance.access.runOperation).toHaveBeenCalledTimes(1)
    expect(defaultInstance.driver.open).toHaveBeenCalledTimes(1)

    await expect(defaultInstance.candidate.run({ create: true }, async () => 'blocked'))
      .rejects.toThrow('KANATA_SQLITE_INCOMPLETE_CREATION')
  })

  it('rejects stale revision, locked auth, restore barriers, background, disposed, and missing password without opening', async () => {
    const { candidate, auth, access, driver } = makeCandidate({ p7ProtectedModuleLoad: true })

    await expect(candidate.loadSession('synthetic-pwd', 0)).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    await expect(candidate.loadSession('synthetic-pwd', /** @type {any} */ ('1'))).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    await expect(candidate.loadSession('synthetic-pwd', -1)).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')

    auth.isLocked = true
    await nextTick()
    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    auth.isLocked = false
    await nextTick()

    restoreState.blocked = true
    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('完整数据恢复尚未完成')
    restoreState.blocked = false

    restoreState.busy = true
    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_STATE_UNKNOWN')
    restoreState.busy = false

    appMock.emitAppState(false)
    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    appMock.emitAppState(true)

    await expect(candidate.loadSession('', 1)).rejects.toThrow('KANATA_SQLITE_UNLOCK_FAILED')
    await expect(candidate.loadSession(/** @type {any} */ (null), 1)).rejects.toThrow('KANATA_SQLITE_UNLOCK_FAILED')

    await candidate.dispose()
    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')

    expect(driver.open).not.toHaveBeenCalled()
    expect(access.runOperation).not.toHaveBeenCalled()
    expect(access.ensureModule).not.toHaveBeenCalled()
  })

  it('opens existing DB once with create:false, confirms health, avoids chat reentry, and disposes password after open', async () => {
    const { candidate, access, driver } = makeCandidate({ p7ProtectedModuleLoad: true })
    const op = createOperation()
    let retainedDeriveKey
    let derivedDuringOpen

    driverMock.setNextOpen(async (context, options) => {
      expect(options).toEqual({ create: false })
      expect(context.sessionRevision).toBe(1)
      expect(context.ownerGeneration).toBe(0)
      retainedDeriveKey = context.deriveKey
      derivedDuringOpen = await context.deriveKey(VALID_SALT)
      return op
    })

    const loaded = await candidate.loadSession('synthetic-master-password', 1)
    expect(loaded).toBe(true)
    expect(driver.open).toHaveBeenCalledTimes(1)
    expect(op.health).toHaveBeenCalledTimes(1)
    expect(op.transaction).not.toHaveBeenCalled()
    expect(access.runOperation).not.toHaveBeenCalled()
    expect(access.ensureModule).not.toHaveBeenCalled()
    expect(derivedDuringOpen).toBeInstanceOf(Uint8Array)
    expect(derivedDuringOpen).toHaveLength(32)

    await expect(retainedDeriveKey(VALID_SALT)).rejects.toThrow('KANATA_SQLITE_UNLOCK_FAILED')

    // Sequential loadSession reuses existing connection and re-confirms health without reopening.
    expect(await candidate.loadSession('synthetic-master-password', 1)).toBe(true)
    expect(driver.open).toHaveBeenCalledTimes(1)
    expect(op.health).toHaveBeenCalledTimes(2)

    // Subsequent run() reuses the loaded connection and respects create:true guard.
    const queryRows = await candidate.run({}, async leased => leased.transaction(tx => tx.query('SELECT 1')))
    expect(queryRows).toEqual([])
    expect(access.runOperation).toHaveBeenLastCalledWith(['chat'],expect.any(Function),expect.objectContaining({requireReady:true,beforeStart:expect.any(Function)}))
    expect(driver.open).toHaveBeenCalledTimes(1)
    await expect(candidate.run({ create: true }, async () => 'no')).rejects.toThrow('KANATA_SQLITE_INCOMPLETE_CREATION')
  })

  it('coalesces concurrent loads for the same owner/revision to one open and rejects mismatched concurrent opens', async () => {
    const { candidate, auth, access, driver } = makeCandidate({ p7ProtectedModuleLoad: true, reactiveAuth: false })
    const op = createOperation()
    let resolveOpen
    driverMock.setNextOpen(() => new Promise(resolve => {
      resolveOpen = resolve
    }))

    const first = candidate.loadSession('synthetic-pwd', 1)
    const second = candidate.loadSession('synthetic-pwd', 1)

    await vi.waitFor(() => expect(driver.open).toHaveBeenCalledTimes(1))

    // Non-reactive revision change while first load is in-flight must reject a different-revision concurrent load safely.
    auth.sessionRevision = 2
    await expect(candidate.loadSession('synthetic-pwd-2', 2)).rejects.toThrow('KANATA_SQLITE_TRANSACTION_BUSY')
    expect(driver.release).not.toHaveBeenCalled()

    // Restore revision to 1 so first/second complete normally and prove coalescing.
    auth.sessionRevision = 1
    resolveOpen(op)
    expect(await Promise.all([first, second])).toEqual([true, true])
    expect(driver.open).toHaveBeenCalledTimes(1)
    expect(op.health).toHaveBeenCalledTimes(1)
    expect(access.runOperation).not.toHaveBeenCalled()
    expect(access.ensureModule).not.toHaveBeenCalled()
  })

  it('rejects loadSession with TRANSACTION_BUSY when run() is already mid-open without disturbing run()', async () => {
    const { candidate, driver } = makeCandidate({ p7ProtectedModuleLoad: true })
    const op = createOperation()
    let resolveRunOpen
    driverMock.setNextOpen(() => new Promise(resolve => {
      resolveRunOpen = resolve
    }))

    const runPromise = candidate.run({}, async leased => {
      await leased.health()
      return 'run-done'
    })
    await vi.waitFor(() => expect(driver.open).toHaveBeenCalledTimes(1))

    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_TRANSACTION_BUSY')
    expect(driver.release).not.toHaveBeenCalled()
    expect(driver.open).toHaveBeenCalledTimes(1)

    resolveRunOpen(op)
    expect(await runPromise).toBe('run-done')
  })

  it('releases invalidated open/health failures safely without invalidating a newer owner', async () => {
    const { candidate, auth, driver } = makeCandidate({ p7ProtectedModuleLoad: true })
    const staleOp = createOperation()
    const freshOp = createOperation()

    let resolveStaleOpen
    driverMock.setNextOpen(() => new Promise(resolve => {
      resolveStaleOpen = resolve
    }))

    const staleLoad = candidate.loadSession('synthetic-old-pwd', 1)
    await vi.waitFor(() => expect(driver.open).toHaveBeenCalledTimes(1))

    // Session revision bumps -> sync watch runs release() once and advances generation to 1.
    auth.sessionRevision = 2
    await nextTick()
    expect(driver.release).toHaveBeenCalledTimes(1)
    expect(candidate.generation.value).toBe(1)

    // Newer owner loads cleanly before stale open settles.
    driverMock.setNextOpen(async (context, options) => {
      expect(options).toEqual({ create: false })
      expect(context.sessionRevision).toBe(2)
      expect(context.ownerGeneration).toBe(1)
      return freshOp
    })
    expect(await candidate.loadSession('synthetic-new-pwd', 2)).toBe(true)
    expect(candidate.generation.value).toBe(1)
    expect(driver.release).toHaveBeenCalledTimes(1)

    // Late settlement of stale owner must reject without releasing or bumping newer owner generation.
    resolveStaleOpen(staleOp)
    await expect(staleLoad).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    expect(staleOp.health).not.toHaveBeenCalled()
    expect(driver.release).toHaveBeenCalledTimes(1)
    expect(candidate.generation.value).toBe(1)

    // Newer owner connection remains usable.
    const used = await candidate.run({}, async leased => leased.health())
    expect(used.cipher).toBe('SQLCipher 4.17.0')
    expect(freshOp.health).toHaveBeenCalledTimes(2)
    expect(driver.open).toHaveBeenCalledTimes(2)
  })

  it('releases unhealthy or late-invalidated state owned by current generation and allows retry', async () => {
    const { candidate, driver } = makeCandidate({ p7ProtectedModuleLoad: true })
    const unhealthyOp = createOperation({
      health: vi.fn(async () => {
        throw Object.assign(new Error('KANATA_SQLITE_INTEGRITY_FAILED'), { code: 'KANATA_SQLITE_INTEGRITY_FAILED' })
      }),
    })
    driverMock.setNextOpen(async () => unhealthyOp)

    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_INTEGRITY_FAILED')
    expect(driver.release).toHaveBeenCalledTimes(1)
    expect(candidate.generation.value).toBe(1)

    const healthyOp = createOperation()
    driverMock.setNextOpen(async () => healthyOp)
    expect(await candidate.loadSession('synthetic-pwd', 1)).toBe(true)
    expect(driver.open).toHaveBeenCalledTimes(2)
    expect(healthyOp.health).toHaveBeenCalledTimes(1)
  })

  it('maps KanataSchemaError during restore block/busy to STATE_UNKNOWN and honors nativeActivityGuard on background', async () => {
    const { candidate, driver } = makeCandidate({ p7ProtectedModuleLoad: true })

    driverMock.setNextOpen(async () => {
      Object.assign(restoreState, { blocked: true })
      throw new KanataSchemaError('KANATA_SCHEMA_WRONG_DATABASE')
    })
    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_STATE_UNKNOWN')
    Object.assign(restoreState, { blocked: false, busy: false })

    // Native activity guard suppresses background release, matching old run() rules.
    driver.release.mockClear()
    beginNativeActivityGuard(Date.now(), 60_000)
    appMock.emitAppState(false)
    expect(driver.release).not.toHaveBeenCalled()
    expect(await candidate.loadSession('synthetic-pwd', 1)).toBe(true)
    expect(driver.open).toHaveBeenCalledTimes(2)
  })

  it('self-releases on non-reactive session drift detected after driver.open or health()', async () => {
    const { candidate, auth, driver } = makeCandidate({ p7ProtectedModuleLoad: true, reactiveAuth: false })
    const opAfterOpen = createOperation()
    driverMock.setNextOpen(async () => {
      auth.sessionRevision = 2
      return opAfterOpen
    })

    await expect(candidate.loadSession('synthetic-pwd', 1)).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    expect(opAfterOpen.health).not.toHaveBeenCalled()
    expect(driver.release).toHaveBeenCalledTimes(1)
    expect(candidate.generation.value).toBe(1)

    const opAfterHealth = createOperation({
      health: vi.fn(async () => {
        auth.sessionRevision = 3
        return {
          cipher: 'SQLCipher 4.17.0',
          journalMode: 'wal',
          synchronous: 2,
          foreignKeys: 1,
          cacheSize: -2048,
          checkpoint: 1000,
          busyTimeout: 5000,
        }
      }),
    })
    driverMock.setNextOpen(async () => opAfterHealth)
    await expect(candidate.loadSession('synthetic-pwd', 2)).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    expect(driver.release).toHaveBeenCalledTimes(2)
    expect(candidate.generation.value).toBe(2)

    const validOp = createOperation()
    driverMock.setNextOpen(async () => validOp)
    expect(await candidate.loadSession('synthetic-pwd', 3)).toBe(true)
    expect(driver.open).toHaveBeenCalledTimes(3)
  })
})
