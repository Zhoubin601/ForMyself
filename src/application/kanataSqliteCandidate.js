// @ts-check
import { computed, shallowRef, watch } from 'vue'
import { App } from '@capacitor/app'
import { isNativeActivityGuardActive } from '../services/nativeActivityGuard.js'
import { assertOrdinaryWriteAllowed, restoreState } from '../platform/storage/restoreState.js'
import { deriveKanataSqliteKek } from '../platform/security/kanataSqliteKek.js'
import { createAndroidKanataSqliteDriver } from '../platform/storage/androidKanataSqliteDriver.js'
import { kanataSchemaAdapter } from '../features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { KanataSchemaError, migrateKanataSchema } from '../features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { createKanataMessageRepository } from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataConversationRepository } from '../features/chat/storage/sqlite/kanataConversationRepository.js'
import { createKanataDeferredReplyRepository } from '../features/chat/storage/sqlite/kanataDeferredReplyRepository.js'

import { createKanataChatViewRepository } from '../features/chat/storage/sqlite/kanataChatViewRepository.js'
import { createKanataSqliteWorldRuntime } from './kanataSqliteWorldRuntime.js'
import { createKanataSqliteAutonomyRuntime } from './kanataSqliteAutonomyRuntime.js'
import { createKanataSqliteLifeCompanion } from './kanataSqliteLifeCompanion.js'
import {executeKanataP7SqliteMemory} from './kanataP7SqliteMemoryPlan.js'
import {executeKanataP7SqliteSummary,readKanataP7SqliteSummaryOutcome} from './kanataP7SqliteSummaryPlan.js'
import { createKanataSqliteDomains } from '../features/chat/storage/sqlite/kanataSqliteDomains.js'

/** Production stays on the existing protected legacy repository. */
export const kanataCanonicalStorage = 'legacy'

/** Explicit synthetic composition, outside the production startup and recovery paths.
 * @param {{
 *  syntheticOnly: true,
 *  access: Pick<ReturnType<typeof import('../stores/protectedAccess.js').useProtectedAccessStore>, 'runOperation'> & { ensureModule?: (id: 'chat') => Promise<boolean> },
 *  auth: Pick<ReturnType<typeof import('../stores/auth.js').useAuthStore>, 'sessionRevision' | 'isLocked'>,
 *  bridge?: import('../platform/storage/kanataSqliteTypes').KanataSqliteBridge,
 *  p7ProtectedModuleLoad?: boolean,
 * }} options */
export function createKanataSqliteCandidate({ syntheticOnly, access, auth, bridge, p7ProtectedModuleLoad = false }) {
  if (syntheticOnly !== true) throw new Error('KANATA_SQLITE_NOT_ACTIVATED')
  const allowP7ProtectedModuleLoad = p7ProtectedModuleLoad === true
  const driver = createAndroidKanataSqliteDriver({
    bridge,
    initialize: async operation => {
      await migrateKanataSchema(kanataSchemaAdapter(operation))
    },
  })
  const generation = shallowRef(0)
  const grantVersion = shallowRef(0)
  const foreground = shallowRef(true)
  let disposed = false

  /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation | undefined} */
  let connection
  /** @type {{ promise: Promise<boolean>, generation: number, sessionRevision: number } | null} */
  let pendingLoad = null
  /** @type {number | null} */
  let openingGeneration = null
  const release = () => {
    connection = undefined
    pendingLoad = null
    openingGeneration = null
    generation.value++
    grantVersion.value++
    return driver.release()
  }
  const onGrantChanged = async () => {
    grantVersion.value++
  }
  const consumerGeneration = computed(() => generation.value + grantVersion.value)
  const stop = watch(() => [auth.sessionRevision, auth.isLocked, restoreState.blocked, restoreState.busy], () => {
    void release().catch(() => {})
  }, { flush: 'sync' })
  const appListener = App.addListener('appStateChange', ({ isActive }) => {
    if (!isActive && isNativeActivityGuardActive()) return
    if (foreground.value === isActive) return
    foreground.value = isActive
    if (!isActive) void release().catch(() => {})
  }).catch(() => undefined)
  const isAvailable = () => !disposed && foreground.value && !auth.isLocked && !restoreState.blocked && !restoreState.busy
  /** Allocate a leased driver connection for a single active open without retaining the password beyond driver.open.
   * @param {{
   *  password: string,
   *  sessionRevision: number,
   *  ownerGeneration: number,
   *  create: boolean,
   *  assertCurrent: () => void,
   *  fromPendingLoad?: boolean,
   * }} options
   * @returns {Promise<import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation>} */
  async function openDriverConnection({ password, sessionRevision, ownerGeneration, create, assertCurrent, fromPendingLoad = false }) {
    if (create && (connection || (!fromPendingLoad && pendingLoad && pendingLoad.generation === generation.value))) {
      throw new Error('KANATA_SQLITE_INCOMPLETE_CREATION')
    }
    if (connection) return connection
    if (openingGeneration === generation.value || (!fromPendingLoad && pendingLoad && pendingLoad.generation === generation.value)) {
      throw Object.assign(new Error('KANATA_SQLITE_TRANSACTION_BUSY'), { code: 'KANATA_SQLITE_TRANSACTION_BUSY' })
    }
    openingGeneration = ownerGeneration
    let activePassword = password
    password = ''
    let openActive = true
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} */
    let opened
    try {
      opened = await driver.open({
        sessionRevision,
        ownerGeneration,
        assertCurrent,
        deriveKey: async salt => {
          if (!openActive) throw Object.assign(new Error('KANATA_SQLITE_UNLOCK_FAILED'), { code: 'KANATA_SQLITE_UNLOCK_FAILED' })
          return deriveKanataSqliteKek(activePassword, salt)
        },
      }, { create })
    } finally {
      openActive = false
      activePassword = ''
      if (openingGeneration === ownerGeneration) openingGeneration = null
    }
    try {
      assertCurrent()
    } catch (error) {
      if (generation.value === ownerGeneration) {
        await release().catch(() => {})
      }
      throw error
    }
    return opened
  }
  /** @template T @param {{create?:boolean, assertOwner?: () => void}} options
   * @param {(operation: import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation) => Promise<T>} action */
  async function run({ create = false, assertOwner = () => {} }, action) {
    assertOwner()
    const requestedGeneration = generation.value
    const requestedRevision = auth.sessionRevision
    const result = await access.runOperation(['chat'], async (/** @type {string} */ password, /** @type {number} */ sessionRevision) => {
      if (requestedRevision !== sessionRevision) throw Object.assign(new Error('KANATA_SQLITE_SESSION_CHANGED'), { code: 'KANATA_SQLITE_SESSION_CHANGED' })
      const assertCurrent = sessionGuard(requestedGeneration, sessionRevision)
      assertCurrent()
      assertOwner()
      let leased = true
      const assertLeased = () => {
        if (!leased) throw new Error('KANATA_SQLITE_LEASE_REVOKED')
        assertCurrent()
        assertOwner()
      }
      try {
        if (!connection || create) {
          const openTask = openDriverConnection({
            password,
            sessionRevision,
            ownerGeneration: requestedGeneration,
            create,
            assertCurrent,
          })
          password = ''
          const opened = await openTask
          assertCurrent()
          assertOwner()
          connection = opened
        } else {
          password = ''
        }
        const base = connection
        /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} */
        const operation = {
          transaction: async work => {
            assertLeased()
            return base.transaction(async tx => {
              const executeBatch = tx.executeBatch
              const value = await work({
                async query(sql, parameters) {
                  assertLeased()
                  const rows = await tx.query(sql, parameters)
                  assertLeased()
                  return rows
                },
                async execute(sql, parameters) {
                  assertLeased()
                  const result = await tx.execute(sql, parameters)
                  assertLeased()
                  return result
                },
                ...(executeBatch ? {
                  async executeBatch(commands) {
                    assertLeased()
                    const result = await executeBatch(commands)
                    assertLeased()
                    return result
                  },
                } : {}),
              })
              assertLeased()
              return value
            })
          },
          health: async () => {
            assertLeased()
            const value = await base.health()
            assertLeased()
            return value
          },
        }
        assertLeased()
        const value = await action(operation)
        assertLeased()
        return { value }
      } catch (error) {
        const failure = /** @type {{code?:string, commitUnconfirmed?:boolean}} */ (error)
        const code = failure?.code
        if (generation.value === requestedGeneration && (code === 'KANATA_SQLITE_LEASE_REVOKED' || code === 'KANATA_SQLITE_ROLLBACK_FAILED')) {
          if (failure?.commitUnconfirmed === true) await release().catch(() => {})
          else await release()
        }
        if (error instanceof KanataSchemaError && (restoreState.blocked || restoreState.busy)) {
          throw Object.assign(new Error('KANATA_SQLITE_STATE_UNKNOWN'), { code: 'KANATA_SQLITE_STATE_UNKNOWN' })
        }
        throw error
      } finally {
        leased = false
      }
    }, allowP7ProtectedModuleLoad ? { requireReady: true, beforeStart: () => {
      assertOwner()
      sessionGuard(requestedGeneration, requestedRevision)()
    } } : {})
    if (!result) throw new Error('KANATA_SQLITE_LEASE_REVOKED')
    if (auth.sessionRevision !== requestedRevision || generation.value !== requestedGeneration || disposed) {
      throw Object.assign(new Error('KANATA_SQLITE_SESSION_CHANGED'), { code: 'KANATA_SQLITE_SESSION_CHANGED' })
    }
    assertOwner()
    return result.value
  }
  /** Load an already-authenticated protected chat session by opening an existing DB (create: false) and confirming health.
   * @param {string} password
   * @param {number} sessionRevision
   * @returns {Promise<boolean>} */
  async function loadSession(password, sessionRevision) {
    if (!Number.isSafeInteger(sessionRevision) || sessionRevision < 0) {
      throw Object.assign(new Error('KANATA_SQLITE_SESSION_CHANGED'), { code: 'KANATA_SQLITE_SESSION_CHANGED' })
    }
    const requestedGeneration = generation.value
    const assertCurrent = sessionGuard(requestedGeneration, sessionRevision)
    assertCurrent()
    if (typeof password !== 'string' || !password) {
      throw Object.assign(new Error('KANATA_SQLITE_UNLOCK_FAILED'), { code: 'KANATA_SQLITE_UNLOCK_FAILED' })
    }
    if (pendingLoad) {
      password = ''
      if (pendingLoad.generation === requestedGeneration && pendingLoad.sessionRevision === sessionRevision) {
        await pendingLoad.promise
        assertCurrent()
        return true
      }
      throw Object.assign(new Error('KANATA_SQLITE_TRANSACTION_BUSY'), { code: 'KANATA_SQLITE_TRANSACTION_BUSY' })
    }
    let secret = password
    password = ''
    let settled = false
    /** @type {{ promise: Promise<boolean>, generation: number, sessionRevision: number }} */
    const currentLoad = {
      generation: requestedGeneration,
      sessionRevision,
      promise: Promise.resolve(false),
    }
    const existing = connection
    const openTask = existing
      ? null
      : openDriverConnection({
          password: secret,
          sessionRevision,
          ownerGeneration: requestedGeneration,
          create: false,
          assertCurrent,
          fromPendingLoad: true,
        })
    secret = ''
    const task = (async () => {
      let releaseOnError = Boolean(existing)
      try {
        const target = existing ?? await /** @type {Promise<import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation>} */ (openTask)
        releaseOnError = true
        assertCurrent()
        if (typeof target?.health !== 'function') {
          throw Object.assign(new Error('KANATA_SQLITE_INTEGRITY_FAILED'), { code: 'KANATA_SQLITE_INTEGRITY_FAILED' })
        }
        const health = await target.health()
        if (!health || typeof health.cipher !== 'string' || !health.cipher.trim()
            || health.journalMode !== 'wal' || health.synchronous !== 2 || health.foreignKeys !== 1) {
          throw Object.assign(new Error('KANATA_SQLITE_INTEGRITY_FAILED'), { code: 'KANATA_SQLITE_INTEGRITY_FAILED' })
        }
        assertCurrent()
        if (generation.value !== requestedGeneration || auth.sessionRevision !== sessionRevision || disposed) {
          throw Object.assign(new Error('KANATA_SQLITE_SESSION_CHANGED'), { code: 'KANATA_SQLITE_SESSION_CHANGED' })
        }
        connection = target
        return true
      } catch (error) {
        const code = /** @type {{code?:string}} */ (error)?.code
        if (generation.value === requestedGeneration && (releaseOnError || code === 'KANATA_SQLITE_LEASE_REVOKED' || code === 'KANATA_SQLITE_ROLLBACK_FAILED')) {
          await release().catch(() => {})
        }
        if (error instanceof KanataSchemaError && (restoreState.blocked || restoreState.busy)) {
          throw Object.assign(new Error('KANATA_SQLITE_STATE_UNKNOWN'), { code: 'KANATA_SQLITE_STATE_UNKNOWN' })
        }
        throw error
      } finally {
        settled = true
        if (pendingLoad === currentLoad) pendingLoad = null
      }
    })()
    currentLoad.promise = task
    if (!settled) pendingLoad = currentLoad
    return task
  }
  /** Construct the connection guard outside the password-bearing operation callback.
   * @param {number} opened @param {number} revision */
  function sessionGuard(opened, revision) {
    return () => {
      if (disposed || auth.isLocked || auth.sessionRevision !== revision || generation.value !== opened || !foreground.value) {
        throw Object.assign(new Error('KANATA_SQLITE_SESSION_CHANGED'), { code: 'KANATA_SQLITE_SESSION_CHANGED' })
      }
      assertOrdinaryWriteAllowed()
      if (restoreState.busy) throw Object.assign(new Error('KANATA_SQLITE_STATE_UNKNOWN'), { code: 'KANATA_SQLITE_STATE_UNKNOWN' })
    }
  }
  /** @template T @param {{assertOwner?: () => void}} options
   * @param {(messages:import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageRepository,
   * conversations:import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataConversationRepository,
   * deferred:ReturnType<typeof createKanataDeferredReplyRepository>,
   * domains:ReturnType<typeof createKanataSqliteDomains>) => Promise<T>} action */
  const withRepositories = (options, action) => run(options, operation => repositories(operation,action))
  /** @template T @param {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} operation
   * @param {(messages:import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageRepository,
   * conversations:import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataConversationRepository,
   * deferred:ReturnType<typeof createKanataDeferredReplyRepository>,
   * domains:ReturnType<typeof createKanataSqliteDomains>)=>Promise<T>} action */
  function repositories(operation,action){
    return action(
      createKanataMessageRepository(operation, {id:()=> 'audit-' + crypto.randomUUID(),clock:Date.now}),
      createKanataConversationRepository(operation),createKanataDeferredReplyRepository(operation),
      createKanataSqliteDomains(operation,{id:()=>crypto.randomUUID(),clock:Date.now}),
    )
  }
  /** One authenticated SQLite transaction, with nested domain operations bound
   * to the exact same transaction. Intended for atomic task/result commit, not provider calls.
   * @type {typeof withRepositories} */
  const withRepositoryTransaction=(options,action)=>run(options,operation=>operation.transaction(tx=>
    repositories({transaction:work=>work(tx),health:operation.health},action)))
  /** @template T @param {{assertOwner?:()=>void}} options
   * @param {(domains:ReturnType<typeof createKanataSqliteDomains>)=>Promise<T>} action */
  const withDomains = (options, action) => run(options, operation =>
    action(createKanataSqliteDomains(operation, { id: () => crypto.randomUUID(), clock: Date.now })))
  /** Per-stage owner-pinned summary operation. The AI callback is never
   * executed inside the native SQLite operation or across an Auth transition.
   * @param {()=>void} outer */
  const summaryOwner=outer=>{
    const expected=generation.value,revision=auth.sessionRevision
    const assertOwner=()=>{
      outer()
      if(!isAvailable()||expected!==generation.value||revision!==auth.sessionRevision)
        throw Object.assign(Error('KANATA_SQLITE_SESSION_CHANGED'),{code:'KANATA_SQLITE_SESSION_CHANGED'})
    }
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} */
    const operation={
      transaction:work=>run({assertOwner},current=>current.transaction(work)),
      health:()=>{throw Error('P7_SUMMARY_HEALTH_UNAVAILABLE')},
    }
    return {operation,assertOwner,tools:{clock:Date.now,id:()=>crypto.randomUUID()}}
  }
  return {
    run,
    withRepositories,
    withRepositoryTransaction,
    withDomains,
    /** @param {Omit<Parameters<typeof executeKanataP7SqliteSummary>[0],'operation'|'tools'>} request */
    organizeSummary: request => executeKanataP7SqliteSummary({...request,...summaryOwner(request.assertOwner)}),
    /** @param {Omit<Parameters<typeof executeKanataP7SqliteMemory>[0],'operation'|'tools'>} request */
    organizeMemory:request=>executeKanataP7SqliteMemory({...request,...summaryOwner(request.assertOwner)}),
    /** @param {Omit<Parameters<typeof readKanataP7SqliteSummaryOutcome>[0],'operation'|'tools'>} request */
    readSummaryOutcome: request => readKanataP7SqliteSummaryOutcome({...request,...summaryOwner(request.assertOwner)}),
    isAvailable,
    generation: computed(() => generation.value),
    grantVersion: computed(() => grantVersion.value),
    /** @param {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope & {assertOwner():void}} request */
    loadConversationView: request => run(request, operation => createKanataChatViewRepository(operation).load(request)),
    /** @param {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope & {assertOwner():void}} request @param {number} cursor */
    readConversationMembers: (request, cursor) => run(request, operation => createKanataChatViewRepository(operation).members(request, cursor)),
    /** @param {()=>number} [clock] */
    createWorldRuntime: clock => createKanataSqliteWorldRuntime({ candidate: { withDomains }, clock, sessionGeneration: () => generation.value, isAvailable, onGrantChanged }),
    /** @param {Omit<Parameters<typeof createKanataSqliteAutonomyRuntime>[0],'candidate'>} options */
    createAutonomyRuntime: options => createKanataSqliteAutonomyRuntime({
      ...options, candidate: { withDomains, withRepositories, isAvailable, generation: consumerGeneration },
    }),
    /** @param {Omit<Parameters<typeof createKanataSqliteLifeCompanion>[0],'candidate'>} options */
    createLifeCompanion: options => createKanataSqliteLifeCompanion({
      ...options,
      candidate: {
        withDomains, withRepositories, isAvailable, generation: consumerGeneration,
        ensureAccess: async () => (typeof access.ensureModule === 'function' ? Boolean(await access.ensureModule('chat')) : false),
      },
    }),
    ...(allowP7ProtectedModuleLoad ? { loadSession } : {}),
    release,
    async dispose() {
      disposed = true
      stop()
      try { await release() }
      finally { await (await appListener)?.remove() }
    },
  }
}
