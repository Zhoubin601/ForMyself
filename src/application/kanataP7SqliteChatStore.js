// @ts-check
import { shallowRef, watch } from 'vue'
import { Capacitor, registerPlugin } from '@capacitor/core'
import { KANATA_P7_QA_PACKAGE_ID, resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'
import { isExactKanataP7Identity, createKanataP7ProtectedChatAdapter } from './kanataP7ProtectedChatRuntime.js'
import { createKanataSqliteCandidate } from './kanataSqliteCandidate.js'
import { createKanataSqliteChatRuntime } from './kanataSqliteChatRuntime.js'
import { createKanataSqliteDeferredConsumer } from './kanataSqliteDeferredConsumer.js'
import { createKanataSqliteActivityConsumer } from './kanataSqliteActivityConsumer.js'
import { retryP7ReadOnlyHandshake } from './p7ReadOnlyHandshakeRetry.js'

const native = /** @type {{p7Authority(input: {nonce: string}): Promise<Record<string, unknown>>}} */ (
  registerPlugin('KanataRuntimeCapability')
)

/** @param {string} code */
function failure(code) {
  return Object.assign(new Error(code), { code })
}

async function probeAuthority() {
  if (Capacitor.getPlatform() !== 'android' || !Capacitor.isPluginAvailable('KanataRuntimeCapability')) {
    performance.mark('kanata:p7:authority-probe:BRIDGE_UNAVAILABLE')
    return false
  }
  return retryP7ReadOnlyHandshake(observeAuthorityOnce)
}

async function observeAuthorityOnce() {
  const nonce = 'p7-' + crypto.randomUUID()
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let timer
  try {
    const reply = await Promise.race([
      native.p7Authority({ nonce }),
      new Promise((_, reject) => { timer = setTimeout(() => reject(failure('P7_HANDSHAKE_TIMEOUT')), 3000) }),
    ])
    const valid = reply?.nonce === nonce && reply.ok === true && reply.bridgeHandshakeOk === true
      && reply.platform === 'android'
    const state = !valid ? 'INVALID_REPLY' : reply.p7SyntheticIdentityActive !== true ? 'IDENTITY_INACTIVE'
      : reply.p7SqliteBridgeActivated !== true ? 'STORE_NOT_READY' : 'READY'
    performance.mark('kanata:p7:authority-probe:' + state)
    return state === 'READY'
  } finally {
    clearTimeout(timer)
  }
}

/** Not registered by default. Requires a pre-existing authoritative P7 database.
 * @param {{
 *   auth: Parameters<typeof createKanataSqliteCandidate>[0]['auth'],
 *   access: Parameters<typeof createKanataSqliteCandidate>[0]['access'],
 *   completion: Parameters<typeof createKanataSqliteChatRuntime>[0]['completion'],
 *   resolveIdentity?: () => Promise<unknown>,
 *   probe?: () => Promise<boolean>,
 *   firstInstall?: {eligible(): Promise<boolean>, initialize(password: string, assertCurrent: () => void, signal?: AbortSignal): Promise<unknown>},
 *   makeCandidate?: typeof createKanataSqliteCandidate,
 *   makeChat?: typeof createKanataSqliteChatRuntime
 * }} options
 */
export function createKanataP7SqliteChatStore({
  auth, access, completion, resolveIdentity = resolveKanataChatEntryIdentity, probe = probeAuthority,
  firstInstall, makeCandidate = createKanataSqliteCandidate, makeChat = createKanataSqliteChatRuntime,
}) {
  /** @type {ReturnType<typeof makeCandidate> | undefined} */
  let candidate
  /** @typedef {Parameters<ReturnType<typeof makeCandidate>['organizeSummary']>[0]['scope']} SummaryScope */
  /** @typedef {{automatic:boolean,force:boolean,signal:AbortSignal}} SummaryOptions */
  /** @typedef {{readSummaryMembers?:(scope:import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope,cursor:number,guard:()=>void)=>ReturnType<ReturnType<typeof makeCandidate>['readConversationMembers']>,
   * organizeSummary?:(scope:SummaryScope,options:SummaryOptions,guard:()=>void)=>ReturnType<ReturnType<typeof makeCandidate>['organizeSummary']>,
   * readSummaryOutcome?:(scope:SummaryScope,taskId:string,guard:()=>void)=>ReturnType<ReturnType<typeof makeCandidate>['readSummaryOutcome']>}} SummaryBindings */
  const bindings = shallowRef(/** @type {{world: ReturnType<ReturnType<typeof makeCandidate>['createWorldRuntime']>, chat: ReturnType<typeof makeChat>, createLifeCompanion: (options?:{onRelease?:()=>void})=>ReturnType<ReturnType<typeof makeCandidate>['createLifeCompanion']>, readRecent: (scope: import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope, guard: () => void) => Promise<import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessagePage>} & SummaryBindings & {createActivityConsumer?:(guard:()=>void,onError?:()=>void)=>ReturnType<typeof createKanataSqliteActivityConsumer>} | null} */ (null))
  const loadError = shallowRef('')
  let epoch = 0
  let loading = false
  /** @type {AbortController | undefined} */
  let bootstrap
  let disposed = false
  /** @type {(() => void) | undefined} */
  let stop
  /** @type {Set<()=>void>} */
  const lifeConsumers = new Set()
  /** @type {Set<AbortController>} */
  const summaryConsumers=new Set()

  function unpublish() {
    const current = bindings.value
    bindings.value = null
    if (!current) return
    // All ordinary-page consumers belong to the exact published native
    // candidate session, not to a separately constructed legacy store.
    for (const close of [...lifeConsumers]) close()
    lifeConsumers.clear()
    for(const controller of summaryConsumers)controller.abort()
    summaryConsumers.clear()
    try { current.world.dispose() }
    finally { void current.chat.dispose().catch(() => {}) }
  }

  async function release() {
    epoch++
    bootstrap?.abort()
    unpublish()
    await candidate?.release()
  }

  async function requireIdentity() {
    if (!isExactKanataP7Identity(await resolveIdentity())) throw failure('P7_SQLITE_AUTHORITY_UNAVAILABLE')
  }

  async function canInitialize() {
    if (!firstInstall) {
      performance.mark('kanata:p7:install-status:NOT_CONFIGURED')
      return false
    }
    try {
      const eligible = await firstInstall.eligible() === true
      performance.mark('kanata:p7:install-status:' + (eligible ? 'ELIGIBLE' : 'INELIGIBLE'))
      return eligible
    } catch {
      performance.mark('kanata:p7:install-status:REJECTED')
      return false
    }
  }

  async function requireResolvable() {
    await requireIdentity()
    if (await probe() === true) return
    if (!await canInitialize()) throw failure('P7_SQLITE_AUTHORITY_UNAVAILABLE')
  }

  /** @param {string} password */
  async function load(password) {
    if (disposed || auth.isLocked || loading || bindings.value) throw failure('P7_SQLITE_SESSION_UNAVAILABLE')
    const revision = auth.sessionRevision
    const ownedEpoch = ++epoch
    const assertCurrent = () => {
      if (ownedEpoch !== epoch || disposed || auth.isLocked || auth.sessionRevision !== revision) {
        throw failure('KANATA_SQLITE_SESSION_CHANGED')
      }
    }
    loading = true
    loadError.value = ''
    try {
      await requireIdentity()
      assertCurrent()
      if (await probe() !== true) {
        if (!firstInstall || !await canInitialize()) throw failure('P7_SQLITE_AUTHORITY_UNAVAILABLE')
        assertCurrent()
        performance.mark('kanata:p7:first-install:start')
        const controller = new AbortController()
        bootstrap = controller
        const stopAuth = watch(() => [auth.sessionRevision, auth.isLocked], () => controller.abort(), { flush: 'sync' })
        try {
          await firstInstall.initialize(password, assertCurrent, controller.signal)
          performance.mark('kanata:p7:first-install:returned')
          assertCurrent()
          if (await probe() !== true) throw failure('P7_SQLITE_AUTHORITY_UNAVAILABLE')
        } finally {
          stopAuth()
          if (bootstrap === controller) bootstrap = undefined
        }
      }
      assertCurrent()
      if (!candidate) {
        const created = makeCandidate({ syntheticOnly: true, p7ProtectedModuleLoad: true, access, auth })
        candidate = created
        stop = watch(created.generation, unpublish, { flush: 'sync' })
      }
      const current = candidate
      if (!current.loadSession) throw failure('P7_SQLITE_SESSION_UNAVAILABLE')
      const generation = current.generation.value
      const pending = current.loadSession(password, revision)
      password = ''
      if (await pending !== true) throw failure('P7_SQLITE_SESSION_UNAVAILABLE')
      assertCurrent()
      if (generation !== current.generation.value || !current.isAvailable()) {
        throw failure('KANATA_SQLITE_SESSION_CHANGED')
      }
      const world = current.createWorldRuntime()
      try {
        const chat = makeChat({ candidate: current, completion, auth, releaseOnDispose: false })
        const next = Object.freeze({ world, chat,
          /** @param {{onRelease?:()=>void}} [options] */
          createLifeCompanion: (options = {}) => {
            const valid = () => bindings.value === next && !disposed && !auth.isLocked
              && auth.sessionRevision === revision && current.isAvailable() && generation === current.generation.value
            if (!valid() || typeof current.createLifeCompanion !== 'function') throw failure('KANATA_SQLITE_SESSION_CHANGED')
            const inner = current.createLifeCompanion({ auth, completion, onRelease: options.onRelease })
            let closed = false
            const close = () => {
              if (closed) return
              closed = true
              lifeConsumers.delete(close)
              inner.dispose()
            }
            lifeConsumers.add(close)
            return Object.freeze({
              /** @type {typeof inner.request} */
              request: async (moduleId, task, options = {}) => {
                if (closed || !valid()) throw failure('KANATA_SQLITE_SESSION_CHANGED')
                // The route owner authenticates first. A stale consumer may
                // never independently prompt or adopt another session.
                const result = await inner.request(moduleId, task, options.mode ? { allowPrompt: false, mode: options.mode, expectedFingerprint: options.expectedFingerprint } : { allowPrompt: false })
                if (closed || !valid()) throw failure('KANATA_SQLITE_SESSION_CHANGED')
                return result
              },
              cancel: () => { if (!closed) inner.cancel() },
              isCurrent: (/** @type {number} */ revision) => !closed && valid() && inner.isCurrent(revision),
              dispose: close,
            })
          },
          ...(typeof current.createAutonomyRuntime==='function'?{
            /** @param {()=>void} guard @param {()=>void} [onError] */
            createActivityConsumer:(guard,onError)=>{
              const assertCurrent=()=>{
                guard()
                if(bindings.value!==next||disposed||auth.isLocked||auth.sessionRevision!==revision
                  ||generation!==current.generation.value||!current.isAvailable())throw failure('KANATA_SQLITE_SESSION_CHANGED')
              }
              assertCurrent()
              const inner=createKanataSqliteActivityConsumer({candidate:current,
                runtime:current.createAutonomyRuntime({auth,completion}),assertCurrent,onError,
                ...(typeof chat.runDueFor==='function'?{deferred:createKanataSqliteDeferredConsumer({candidate:current,chat,assertCurrent,onError})}:{})})
              let closed=false
              const close=()=>{
                if(closed)return
                closed=true
                lifeConsumers.delete(close)
                inner.dispose()
              }
              lifeConsumers.add(close)
              return Object.freeze({tick:inner.tick,dispose:close})
            },
          }:{}),
          ...(typeof current.organizeSummary==='function'&&typeof current.readSummaryOutcome==='function'&&typeof current.readConversationMembers==='function'?{
            /** @type {NonNullable<SummaryBindings['readSummaryMembers']>} */
            readSummaryMembers:async(scope,cursor,guard)=>{
              const assertOwner=()=>{
                guard();if(bindings.value!==next||disposed||auth.isLocked||auth.sessionRevision!==revision
                  ||generation!==current.generation.value||!current.isAvailable())throw failure('KANATA_SQLITE_SESSION_CHANGED')
              }
              assertOwner();const result=await current.readConversationMembers({...scope,assertOwner},cursor);assertOwner();return result
            },
            /** @type {NonNullable<SummaryBindings['organizeSummary']>} */
            organizeSummary:async(scope,options,guard)=>{
              const assertOwner=()=>{if(bindings.value!==next||disposed||auth.isLocked||auth.sessionRevision!==revision
                ||generation!==current.generation.value||!current.isAvailable())throw failure('KANATA_SQLITE_SESSION_CHANGED')}
              guard();assertOwner()
              const controller=new AbortController(),abort=()=>controller.abort()
              options.signal.addEventListener('abort',abort,{once:true})
              if(options.signal.aborted)controller.abort()
              summaryConsumers.add(controller)
              try{
                const result=await current.organizeSummary({scope,options:{automatic:options.automatic,force:options.force},
                  signal:controller.signal,completion,assertOwner})
                assertOwner();guard();return result
              }finally{options.signal.removeEventListener('abort',abort);summaryConsumers.delete(controller)}
            },
            /** @type {NonNullable<SummaryBindings['readSummaryOutcome']>} */
            readSummaryOutcome:async(scope,taskId,guard)=>{
              const assertOwner=()=>{
                guard();if(bindings.value!==next||disposed||auth.isLocked||auth.sessionRevision!==revision
                  ||generation!==current.generation.value||!current.isAvailable())throw failure('KANATA_SQLITE_SESSION_CHANGED')
              }
              assertOwner();const result=await current.readSummaryOutcome({scope,taskId,assertOwner});assertOwner();return result
            },
          }:{}),
          /** @type {(scope: import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope, guard: () => void) => Promise<import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessagePage>} */
          readRecent: (scope, guard) => current.withRepositories({ assertOwner: () => {
            guard()
            if (bindings.value !== next || !current.isAvailable() || generation !== current.generation.value) {
              throw failure('KANATA_SQLITE_SESSION_CHANGED')
            }
          } }, messages => messages.recent(scope)),
        })
        bindings.value = next
      } catch (error) {
        world.dispose()
        throw error
      }
      return true
    } catch (error) {
      if (ownedEpoch === epoch) {
        loadError.value = 'P7_SQLITE_CHAT_LOAD_FAILED'
        await release().catch(() => {})
      }
      throw error
    } finally {
      password = ''
      loading = false
    }
  }

  const store = Object.freeze({
    get isDataLoaded() { return bindings.value !== null },
    get loadError() { return loadError.value },
    get saveError() { return '' },
    get bindings() { return bindings.value },
    release,
    suspendPersistence: release,
    // No legacy persistence is ever attempted in this adapter.
    async reencrypt() { throw failure('P7_SQLITE_ROTATION_UNAVAILABLE') },
    async flush() { throw failure('P7_SQLITE_FLUSH_UNAVAILABLE') },
  })
  const adapter = createKanataP7ProtectedChatAdapter({
    packageId: KANATA_P7_QA_PACKAGE_ID,
    resolve: async () => {
      if (disposed) throw failure('P7_SQLITE_SESSION_UNAVAILABLE')
      await requireResolvable()
      if (disposed) throw failure('P7_SQLITE_SESSION_UNAVAILABLE')
      return store
    },
    load: (target, password) => {
      if (target !== store) throw failure('P7_SQLITE_SESSION_UNAVAILABLE')
      return load(password)
    },
  })
  return {
    adapter,
    async dispose() {
      if (disposed) return
      disposed = true
      try { await release() }
      finally {
        stop?.()
        await candidate?.dispose()
      }
    },
  }
}
