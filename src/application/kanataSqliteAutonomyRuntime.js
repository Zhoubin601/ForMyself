// @ts-check
import { watch } from 'vue'
import { kanataAutonomyPolicy, kanataLocalTime } from '../features/chat/autonomy/kanataAutonomy.js'
import { kanataQuietTime } from '../features/chat/autonomy/kanataContact.js'
import { deliverKanataNotification, requestKanataNotificationPermission } from '../platform/kanataNotifications.js'
import { completeChat } from './aiClient.js'
import {executeKanataSocialScene} from './kanataSqliteSocialContext.js'
import {readKanataSqliteContactContext,contactContextSignature} from './kanataSqliteContactContext.js'

/** @typedef {Pick<ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>,'withDomains'>
 * & {withRepositories?:ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>['withRepositories'],
 * isAvailable?:()=>boolean,generation?:import('vue').Ref<number>}} Candidate */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataSqliteDomains} Domains */

/** @param {unknown} condition @param {string} code */
function need(condition, code) {
  if (!condition) throw Object.assign(new Error(code), { code })
}

/** @param {{
 * candidate: Candidate,
 * auth: { sessionRevision: number, isLocked?: boolean },
 * completion?: typeof completeChat,
 * notify?: typeof deliverKanataNotification,
 * requestPermission?: typeof requestKanataNotificationPermission,
 * clock?: () => number,
 * }} options */
export function createKanataSqliteAutonomyRuntime({
  candidate, auth, completion = completeChat, notify = deliverKanataNotification,
  requestPermission = requestKanataNotificationPermission, clock = Date.now,
}) {
  let disposed = false
  let generation = 0
  let selectedWorldId = ''
  /** @type {AbortController | null} */
  let controller = null

  const cancel = () => {
    controller?.abort()
    controller = null
  }
  const reset = () => {
    generation++
    cancel()
  }
  const isAvailable = () => candidate.isAvailable ? candidate.isAvailable() : true
  const stopGeneration = candidate.generation ? watch(candidate.generation, reset, { flush: 'sync' }) : () => {}
  const stopAvailability = candidate.isAvailable ? watch(candidate.isAvailable, available => {
    if (!available) reset()
  }) : () => {}

  /** @param {string} worldId */
  function select(worldId) {
    reset()
    selectedWorldId = worldId
    const ownGeneration = ++generation
    const session = auth.sessionRevision
    const assertOwner = () => {
      need(!disposed && isAvailable() && auth.sessionRevision === session
        && generation === ownGeneration && selectedWorldId === worldId && !controller?.signal.aborted,
        'KANATA_WORLD_OWNER_EXPIRED')
    }
    /** @template T @param {(domains:Domains)=>Promise<T>} work @param {()=>void} [guard] */
    const run = (work, guard = () => {}) => candidate.withDomains({
      assertOwner() {
        assertOwner()
        guard()
      },
    }, work)

    /** @param {()=>void} [guard] */
    const advance = async (guard = () => {}) => {
      const now = clock()
      let windows = 0, skippedMs = 0
      while (windows < 6) {
        const plan = await run(domains => domains.autonomy.plan(worldId, now), guard)
        if (!plan) break
        await run(domains => domains.autonomy.completeWindow(plan, now), guard)
        windows++
        skippedMs += plan.skippedMs
      }
      return { windows, skippedMs }
    }

    /** @param {()=>void} [guard] */
    const runSocial = async (guard = () => {}) => {
      need(!controller, 'SOCIAL_BUSY')
      const abort = new AbortController()
      controller = abort
      const assertActive = () => {
        guard()
        need(!disposed && !abort.signal.aborted && isAvailable()
          && auth.sessionRevision === session && generation === ownGeneration && selectedWorldId === worldId,
          'ABORTED')
      }
      /** @type {Awaited<ReturnType<Domains['autonomy']['beginSocial']>> | undefined} */
      let begun
      try {
        const now = clock()
        const plan = await candidate.withDomains({ assertOwner: assertActive }, domains => domains.autonomy.planSocial(worldId, now))
        if (!plan) return { status: /** @type {const} */ ('not-needed') }
        const activeBegun = await candidate.withDomains({ assertOwner: assertActive }, domains => domains.autonomy.beginSocial(plan, now))
        begun = activeBegun
        const saved=await executeKanataSocialScene({candidate,assertActive,clock,worldId,plan,begun:activeBegun,completion,signal:abort.signal})
        return {status:/** @type {const} */('succeeded'),eventId:saved.eventId,task:saved.task}
      } catch (error) {
        if (begun && !disposed && isAvailable() && auth.sessionRevision === session && generation === ownGeneration && selectedWorldId === worldId) {
          await candidate.withDomains({}, domains =>
            domains.autonomy.failTask(worldId, /** @type {NonNullable<typeof begun>} */ (begun).task.id, /** @type {NonNullable<typeof begun>} */ (begun).lease, 'SOCIAL_GENERATION_FAILED')).catch(() => {})
        }
        throw error
      } finally {
        if (controller === abort) controller = null
      }
    }

    /** @param {()=>void} [guard] */
    const runContact = async (guard = () => {}) => {
      need(!controller, 'CONTACT_BUSY')
      const abort = new AbortController()
      controller = abort
      const assertActive = () => {
        guard()
        need(!disposed && !abort.signal.aborted && isAvailable()
          && auth.sessionRevision === session && generation === ownGeneration && selectedWorldId === worldId,
          'ABORTED')
      }
      /** @type {Awaited<ReturnType<Domains['autonomy']['beginContact']>> | undefined} */
      let begun
      let committed=false
      try {
        const now = clock()
        const task = await candidate.withDomains({ assertOwner: assertActive }, domains => domains.autonomy.planContact(worldId, now))
        if (!task || !task.hasContact || task.notBefore > now) return { status: /** @type {const} */ ('not-needed') }
        const activeBegun = await candidate.withDomains({ assertOwner: assertActive }, domains => domains.autonomy.beginContact(worldId, task.id, clock()))
        begun = activeBegun
        const { lease } = activeBegun
        const instanceId = /** @type {string} */ (activeBegun.task.instanceId)
        const conversationId = /** @type {string} */ (activeBegun.task.conversationId)
        const verifyContact=()=>candidate.withDomains({assertOwner:assertActive},domains=>domains.autonomy.verifyContactAttempt(worldId,task.id,lease,clock()))
        const readContactContext=()=>readKanataSqliteContactContext({candidate,assertActive,worldId,task:activeBegun.task,lease,clock})
        const initialCtx = await readContactContext()
        const verifyPrepared=async()=>{
          const current=await readContactContext()
          need(contactContextSignature(current)===contactContextSignature(initialCtx),'STALE_CONTEXT')
          await verifyContact();assertActive()
        }
        const response = await completion({
          messages: initialCtx.built.messages, signal: abort.signal, stream: false, maxTokens: 400,
          beforeTransport:verifyPrepared,
          async onAttempt(attempt) {
            assertActive()
            if(attempt.status==='pending')await verifyPrepared()
            await candidate.withDomains({ assertOwner: assertActive }, domains => domains.usage.record({
              ...attempt, worldId, conversationId, instanceId, turnId: task.id, purpose: 'proactive',
            }))
            assertActive()
          },
        })
        await verifyPrepared()
        const freshCtx = await readContactContext()
        need(contactContextSignature(freshCtx)===contactContextSignature(initialCtx),'STALE_CONTEXT')
        const finished = await candidate.withDomains({ assertOwner: assertActive }, domains =>
          domains.autonomy.completeContact(worldId, task.id, lease, response.content, freshCtx.built.lifeSources, clock(), {
            memoryIds: freshCtx.promptInput.knowledge.memories.map((/** @type {{id:string}} */ m) => m.id),
            messageIds: freshCtx.history.map(m => m.id),
            eventIds: freshCtx.promptInput.verified.events.map((/** @type {{id:string}} */ e) => e.id),
          }))
        committed=true
        assertActive()
        // Delivery/bookkeeping is a separate post-commit effect. Failure
        // cannot turn an already saved proactive message into a failed AI
        // generation or admit another delivery for its task.
        let claimed=false
        const requireDeliveryCurrent=async()=>{
          assertActive()
          const cfg=await candidate.withDomains({assertOwner:assertActive},domains=>domains.autonomy.readConfig(worldId))
          need(!cfg.world.archived&&cfg.world.notificationsEnabled
            &&!kanataQuietTime({worlds:[cfg.world],autonomyPolicies:[cfg.policy]},worldId,clock()),'CONTACT_NOTIFICATION_DISABLED')
          assertActive()
        }
        try {
          if(activeBegun.contact){
            await requireDeliveryCurrent()
            await candidate.withDomains({assertOwner:assertActive},domains=>
              domains.autonomy.setContactNotificationState(worldId,task.id,'dispatching',clock()))
            claimed=true
            await requireDeliveryCurrent()
            const delivered=await notify({
              notificationId:activeBegun.contact.notificationId,
              taskId:task.id,
            },{assertCurrent:requireDeliveryCurrent})
            assertActive()
            await candidate.withDomains({assertOwner:assertActive},domains=>
              domains.autonomy.setContactNotificationState(worldId,task.id,
                delivered?.status==='scheduled'?'sent':delivered?.status==='denied'?'denied':'failed'))
          }
        } catch {
          // If the claim itself failed or the owner was revoked, do not
          // assume authority to write a result or replay a platform call.
          if(claimed){
            try{
              assertActive()
              await candidate.withDomains({assertOwner:assertActive},domains=>
                domains.autonomy.setContactNotificationState(worldId,task.id,'failed'))
            }catch{/* Claim can be durable/ambiguous; never replay. */}
          }
        }
        assertActive()
        return { status: /** @type {const} */ ('succeeded'), message: finished.message, task: finished.task }
      } catch (error) {
        if (!committed && begun && !disposed && isAvailable() && auth.sessionRevision === session && generation === ownGeneration && selectedWorldId === worldId) {
          await candidate.withDomains({}, domains =>
            domains.autonomy.failTask(worldId, /** @type {NonNullable<typeof begun>} */ (begun).task.id, /** @type {NonNullable<typeof begun>} */ (begun).lease, 'CONTACT_GENERATION_FAILED')).catch(() => {})
        }
        throw error
      } finally {
        if (controller === abort) controller = null
      }
    }

    return {
      /** @param {'ordinary'|'god'} mode @param {Parameters<Domains['events']['userActivityPage']>[2]} cursor @param {()=>void} [guard] */
      userActivityPage: (mode,cursor,guard=()=>{}) => run(domains => domains.events.userActivityPage(worldId,mode,cursor),guard),
      /** @param {'ordinary'|'god'} mode @param {string} eventId @param {()=>void} [guard] */
      userActivityPrivateScene: (mode,eventId,guard=()=>{}) => run(domains => domains.events.userActivityPrivateScene(worldId,mode,eventId),guard),
      /** @param {'ordinary'|'god'} mode @param {string} eventId @param {()=>void} [guard] */
      userActivityGroup: (mode,eventId,guard=()=>{}) => run(domains=>domains.events.userActivityGroup(worldId,mode,eventId),guard),
      readConfig: (guard = () => {}) => run(domains => domains.autonomy.readConfig(worldId), guard),
      actorFlagsPage: (cursor = '', guard = () => {}) => run(domains => domains.autonomy.actorFlagsPage(worldId, cursor), guard),
      schedulesPage: (cursor = '', guard = () => {}) => run(domains => domains.autonomy.schedulesPage(worldId, cursor), guard),
      /** @param {Parameters<Domains['autonomy']['setActivity']>[2]} flags @param {number} revision @param {()=>void} [guard] */
      setActivity: (flags, revision, guard = () => {}) => run(domains => domains.autonomy.setActivity(worldId, revision, flags, clock()), guard),
      /** @param {Parameters<Domains['autonomy']['configure']>[2]} fields @param {number} revision @param {()=>void} [guard] */
      configure: (fields, revision, guard = () => {}) => run(domains => domains.autonomy.configure(worldId, revision, fields, clock()), guard),
      requestNotificationPermission: () => requestPermission(),
      advance, runSocial, runContact, cancel,
      localTime: () => kanataLocalTime(clock(), 'UTC'),
      policyDefaults: () => kanataAutonomyPolicy({ autonomyPolicies: [] }, worldId),
    }
  }

  return {
    select, cancel,
    dispose() {
      disposed = true
      reset()
      stopGeneration()
      stopAvailability()
    },
  }
}
