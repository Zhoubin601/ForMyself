// @ts-check
import { shallowRef, watch } from 'vue'
import { createKanataChatViewModel } from '../features/chat/kanataChatViewModel.js'
import { selectKanataSqliteSpeakers } from './kanataSqliteSpeakerSelection.js'
import { kanataReplyLimits } from '../features/chat/domain/groupReplyLimits.js'
import { readKanataSqliteReplyContext } from './kanataSqliteReplyContext.js'
import { commitKanataSqlitePreparedReply } from './kanataSqliteReplyCommit.js'

/** @typedef {import('../features/chat/domain/kanataTypes').Message} Message */
/** @typedef {import('../features/chat/domain/kanataTypes').Conversation} Conversation */
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope} Scope */
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageRepository} Repository */
/** @typedef {ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>} Candidate */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataSqliteDomains} Domains */
/** @typedef {Awaited<ReturnType<typeof readKanataSqliteReplyContext>>} ReplyContext */
/** @typedef {NonNullable<Awaited<ReturnType<ReturnType<typeof import('../features/chat/storage/sqlite/kanataDeferredReplyRepository.js').createKanataDeferredReplyRepository>['claimOwned']>>>} OwnedTask */
/** @typedef {{text?:string,retryMessageId?:string,replyToMessageId?:string,replyToRevision?:number,stream?:boolean,delayMs?:number,
 * persistDelay?:boolean,timing?:'configured'|'immediate',
 * onDelta?:(value:{instanceId:string,name:string,content:string})=>void}} SendOptions */

/** @param {unknown} condition @param {string} code */
function requireCurrent(condition, code) {
  if (!condition) throw Object.assign(new Error(code), { code })
}

/** @param {number} ms @param {AbortSignal} signal */
function waitForReply(ms, signal) {
  return new Promise((resolve, reject) => {
    if (signal.aborted) { reject(new Error('ABORTED')); return }
    const timer = setTimeout(() => { signal.removeEventListener('abort', abort); resolve(undefined) }, ms)
    function abort() { clearTimeout(timer); reject(new Error('ABORTED')) }
    signal.addEventListener('abort', abort, { once: true })
  })
}

/** Synthetic application composition for the message slice. The production composition
 * continues using its existing runtime and task/usage/backup participants.
 * @param {{
 * candidate: Candidate, completion: typeof import('./aiClient.js').completeChat,
 * auth: Pick<ReturnType<typeof import('../stores/auth.js').useAuthStore>,'isLocked'|'sessionRevision'>,
 * lifeReaders?: Parameters<typeof import('./kanataLifeContext.js').collectKanataLifeContext>[2],
 * onAttempt?: (attempt: import('../platform/ai/completionTypes').CompletionAttempt & Scope & {instanceId:string,turnId:string}) => Promise<unknown>,
 * releaseOnDispose?: boolean, clock?: () => number, id?: () => string
 * }} options */
export function createKanataSqliteChatRuntime({ candidate, completion, auth, lifeReaders = {}, onAttempt, releaseOnDispose = true, clock = Date.now, id = () => crypto.randomUUID() }) {
  const revision = shallowRef(0)
  const isAvailable = () => !disposed && candidate.isAvailable()
  const messageRevision = shallowRef(0)
  const pendingReply = shallowRef(/** @type {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataDeferredReply|null} */ (null))
  /** @type {Scope | null} */
  let selected = null
  /** @type {AbortController | undefined} */
  let controller
  /** @type {ReturnType<typeof owner>|undefined} */
  let controllerOwner
  let disposed = false
  /** @type {ReturnType<typeof owner>|undefined} */
  let processingDue
  /** @type {ReturnType<typeof setTimeout>|undefined} */
  let timer
  const cancel = () => {
    controller?.abort()
    controller = undefined
    controllerOwner=undefined
  }
  const clear = () => {
    revision.value++
    cancel()
    clearTimeout(timer)
    pendingReply.value = null
    processingDue = undefined
  }
  let pollOnActivate = true
  /** @param {Scope | null} scope @param {{ poll?: boolean }} [options] */
  const activate = (scope, { poll = true } = {}) => {
    pollOnActivate = poll
    if (scope?.worldId === selected?.worldId && scope?.conversationId === selected?.conversationId) return
    selected = scope && Object.freeze({ ...scope })
    clear()
    if (scope && pollOnActivate && isAvailable()) schedulePoll(0)
  }
  const stopInvalidation = watch([candidate.generation, ...(candidate.grantVersion ? [candidate.grantVersion] : [])], clear, { flush: 'sync' })
  const stopAvailability = watch(candidate.isAvailable, available => {
    if (available && selected && pollOnActivate) schedulePoll(0)
  })
  /** @param {string} conversationId */
  function owner(conversationId) {
    const scope = selected, generation = revision.value, session = auth.sessionRevision
    if (!scope || scope.conversationId !== conversationId) throw new Error('KANATA_SQLITE_SESSION_CHANGED')
    return {
      scope,
      assertOwner() {
        requireCurrent(isAvailable() && revision.value === generation && auth.sessionRevision === session
          && scope === selected, 'KANATA_SQLITE_SESSION_CHANGED')
      },
    }
  }
  /** @param {number} ms */
  function schedulePoll(ms) {
    clearTimeout(timer)
    if(pollOnActivate)timer = setTimeout(() => { void runDue().catch(() => {}) }, ms)
  }

  async function runDue() {
    if (!isAvailable() || !selected) return
    if (controller||processingDue) { schedulePoll(30000); return }
    return processDue(owner(selected.conversationId),true)
  }
  /** Other due conversations use the same already-loaded candidate and same
   * single-flight reply worker without changing selected UI scope.
   * @param {Scope} scope @param {()=>void} guard @param {AbortSignal} signal */
  async function runDueFor(scope,guard,signal){
    guard()
    if(!isAvailable()||controller||processingDue||signal.aborted)return
    const generation=revision.value,session=auth.sessionRevision
    const request={scope:Object.freeze({...scope}),assertOwner(){
      guard()
      requireCurrent(!signal.aborted&&isAvailable()&&revision.value===generation&&auth.sessionRevision===session,'KANATA_SQLITE_SESSION_CHANGED')
    }}
    const abort=()=>{if(controllerOwner===request)cancel()}
    signal.addEventListener('abort',abort,{once:true})
    try{return await processDue(request,false)}
    finally{signal.removeEventListener('abort',abort)}
  }
  /** @param {ReturnType<typeof owner>} request @param {boolean} selectedPoll */
  async function processDue(request,selectedPoll){
    const {scope}=request
    processingDue=request
    try {
      const task = await candidate.withRepositories(request, (_messages, _conversations, deferred) =>
        deferred.claimOwned(scope, clock()))
      if (task) {
        let success = false,settled=false
        try {
          const result=await send(scope.conversationId, { retryMessageId: task.sourceId, timing: 'immediate', stream: false },task,request)
          success = true
          settled='deferredSettled' in result&&result.deferredSettled===true
        } finally {
          request.assertOwner()
          if(!settled)await candidate.withRepositories(request, (_messages, _conversations, deferred) =>
            deferred.finishOwned(scope, task, clock(),success))
        }
      }
    } finally {
      if (processingDue === request) {
        processingDue = undefined
        request.assertOwner()
        if(selectedPoll||sameScope(scope,selected)){
          const task = await candidate.withRepositories(request, (_messages, _conversations, deferred) => deferred.pending(scope))
          request.assertOwner()
          pendingReply.value = task
          schedulePoll(task ? Math.min(30000, Math.max(200, task.notBefore - clock())) : 30000)
        }
      }
    }
  }

  /** @param {Scope} left @param {Scope|null} right */
  const sameScope=(left,right)=>left.worldId===right?.worldId&&left.conversationId===right?.conversationId
  /** @param {string} conversationId @param {SendOptions} options @param {OwnedTask} [deferredLease]
   * @param {ReturnType<typeof owner>} [deferredOwner] */
  async function send(conversationId, options,deferredLease,deferredOwner) {
    requireCurrent(!controller, 'KANATA_REPLY_BUSY')
    if(deferredLease)requireCurrent(typeof candidate.withRepositoryTransaction==='function','KANATA_DEFERRED_ATOMIC_COMMIT_UNAVAILABLE')
    const request = deferredOwner??owner(conversationId)
    requireCurrent(request.scope.conversationId===conversationId,'KANATA_SQLITE_SESSION_CHANGED')
    const abort = new AbortController()
    controller = abort
    controllerOwner=request
    const { scope } = request
    const assertOwner = () => {
      request.assertOwner()
      requireCurrent(!abort.signal.aborted, 'ABORTED')
    }
    const assertCommitOwner=()=>{
      assertOwner()
      if(deferredLease)requireCurrent(clock()<deferredLease.leaseUntil&&clock()<=deferredLease.expiresAt,'KANATA_DEFERRED_LEASE_EXPIRED')
    }
    let sourceSaved = false
    /** @type {string | undefined} */
    let pendingMessageId
    try {
      const manualWait = options.delayMs ?? 0
      requireCurrent(Number.isSafeInteger(manualWait) && manualWait >= 0 && manualWait <= 30000, 'INVALID_REPLY_DELAY')
      const turn = await candidate.withRepositories({ assertOwner }, async (messages, _conversations, deferred, domains) => {
        if(deferredLease)await deferred.verifyOwned(scope,deferredLease,clock())
        const overview = await domains.chatView.summary(scope)
        if (!overview || overview.conversation.type === 'character' || overview.world.archived) throw new Error('CONVERSATION_UNAVAILABLE')
        const { conversation } = overview
        const world = await domains.worlds.get(scope.worldId)
        if (!world || world.world.archived) throw new Error('CONVERSATION_UNAVAILABLE')
        const { identity } = world
        const latest = await messages.latestState(scope, 'user')
        const retryState = options.retryMessageId ? await messages.state(scope, options.retryMessageId) : null
        if (options.retryMessageId) requireCurrent(retryState && latest?.id === retryState.id
          && retryState.senderId === identity.id && !retryState.deleted && retryState.status === 'complete', 'RETRY_SOURCE_UNAVAILABLE')
        if(deferredLease)requireCurrent(retryState?.id===deferredLease.sourceId&&retryState?.revision===deferredLease.sourceRevision,'STALE_TURN')
        else if(retryState)requireCurrent(!await deferred.runningSource(scope,retryState.id,retryState.revision,clock()),'KANATA_DEFERRED_OWNED')
        const retry = retryState ? await messages.retrySource(scope,retryState.id) : null
        const text = retry?.content ?? String(options.text ?? '').trim()
        requireCurrent(text && text.length <= 8000, 'INVALID_MESSAGE')
        const previousSpeaker = await messages.latestState(scope, 'assistant')
        const speakers = await selectKanataSqliteSpeakers(domains.chatView, scope, conversation.type, identity.displayName, text,
          kanataReplyLimits(conversation).maxSpeakers, previousSpeaker?.senderId, assertOwner)
        const replyTo = options.replyToMessageId ? await messages.state(scope, options.replyToMessageId) : null
        if (options.replyToMessageId) requireCurrent(replyTo && !replyTo.deleted && replyTo.status === 'complete'
          && replyTo.revision === options.replyToRevision, 'RETRY_SOURCE_UNAVAILABLE')
        const turnId = 'turn-' + id()
        /** @type {Message} */
        const source = retry ?? {
          id: 'message-' + id(), ...scope, role: 'user', senderType: 'user', senderId: identity.id,
          senderNameSnapshot: identity.displayName, content: text,
          createdAt: Math.max(clock(), (latest?.createdAt ?? -1) + 1, (previousSpeaker?.createdAt ?? -1) + 1),
          revision: 1, status: 'complete', turnId, batchId: turnId,
          ...(replyTo && { replyToMessageId: replyTo.id, replyToRevision: replyTo.revision }),
        }
        const prior = retry ? await messages.completedReplies(scope, source.id) : []
        const needsReply = prior.length < kanataReplyLimits(conversation).maxMessages &&
          speakers.some(speaker => !prior.some(message => message.senderId === speaker))
        const timing = conversation.replyTiming
        const activityWait = options.timing !== 'immediate' && needsReply && timing?.enabled && world.world.autonomyEnabled
          && await domains.autonomy.anySpeakerBusy(scope.worldId, speakers, clock(), world.world.timeZone) ? timing.waitMs : 0
        const wait = options.timing === 'immediate' || !needsReply ? 0 : manualWait || activityWait
        const activityDelayed = Boolean(activityWait && !manualWait)
        const shouldDefer = Boolean(wait && (options.persistDelay || activityWait))
        const now = clock()
        if (!retry) pendingMessageId = source.id
        const pending = await domains.turns.save(scope, {
          source, retry: Boolean(retry), conversationRevision: conversation.revision,
          ...(shouldDefer && { deferred: {
            id: 'deferred-' + id(), sourceId: source.id, sourceRevision: source.revision,
            notBefore: now + wait, expiresAt: now + 2 * 3600000, activityDelay: activityDelayed,
          } }),
        })
        sourceSaved = true
        assertOwner()
        if (!retry) messageRevision.value++
        if(sameScope(scope,selected))pendingReply.value = pending
        if (shouldDefer) {
          schedulePoll(wait)
          return { source, speakers, conversation, wait: 0, deferred: true, activityDelayed }
        }
        return { source, speakers, conversation, wait, deferred: false, activityDelayed: false }
      })
      if (turn.deferred) {
        return { messageId: turn.source.id, turnId: turn.source.turnId, deferred: true, activityDelayed: turn.activityDelayed }
      }
      if (turn.wait) await waitForReply(turn.wait, abort.signal)
      const limits = kanataReplyLimits(turn.conversation)
      let deferredSettled=false
      /** @type {string[]} */
      const responded=[]
      for (const [index, instanceId] of turn.speakers.entries()) {
        const context = await replyContext(instanceId)
        if (context.done.some(message => message.senderId === instanceId)) continue
        const remaining = limits.maxMessages - context.done.length
        if (remaining <= 0) break
        const bubbleLimit = Math.min(4, remaining - Math.min(turn.speakers.length - index - 1, remaining - 1))
        // Every physical provider attempt must still own the exact prompt
        // and life authority, including truncation/fallback retries. A later
        // response CAS alone cannot prevent sending already-revoked data.
        const requirePrepared = async () => {
          assertOwner()
          const current=await replyContext(instanceId)
          requireCurrent(current.fingerprint===context.fingerprint,'STALE_CONTEXT')
          assertOwner()
        }
        const response = await completion({
          messages: context.prompt.messages, signal: abort.signal, stream: options.stream !== false,
          onDelta(content) {
            // Data-bearing context is not previewed before its final
            // authorization check/CAS, since a delta cannot recheck SQL grants.
            if (context.prompt.lifeSources.length || abort.signal.aborted) return
            try { assertOwner() } catch { return }
            options.onDelta?.({ instanceId, name: context.name, content })
          },
          // Final check after pending durability acknowledgement, inside
          // the detailed transport's exception/terminal receipt boundary.
          beforeTransport: requirePrepared,
          async onAttempt(attempt) {
            // Terminal usage remains attributable even after the task lease
            // expired. Do not thereby grant another dispatch or message write.
            assertOwner()
            const usage = { ...attempt, ...scope, instanceId, turnId: turn.source.turnId, purpose: /** @type {const} */ ('chat') }
            if (onAttempt) {
              if(attempt.status==='pending')await requirePrepared()
              await onAttempt(usage)
            } else if(attempt.status==='pending') {
              await candidate.withRepositories({assertOwner},async(messages,_conversations,deferred,domains)=>{
                if(deferredLease)await deferred.verifyOwned(scope,deferredLease,clock())
                const current=await readContext(messages,instanceId,domains)
                requireCurrent(current.fingerprint===context.fingerprint,'STALE_CONTEXT')
                assertOwner()
                await domains.usage.record(usage)
              })
            } else {
              // Preserve the actual terminal accounting even if a grant
              // changed after the request; it is not fresh transport permission.
              await candidate.withDomains({ assertOwner }, domains => domains.usage.record(usage))
            }
            assertOwner()
          },
        })
        assertOwner()
        /** @type {typeof candidate.withRepositories} */
        const commit=deferredLease?candidate.withRepositoryTransaction:candidate.withRepositories
        requireCurrent(typeof commit==='function','KANATA_DEFERRED_ATOMIC_COMMIT_UNAVAILABLE')
        const finalDeferred=Boolean(deferredLease&&(remaining===1||!/** @type {string[]} */ (turn.speakers).slice(index+1).some(speaker=>!context.done.some(item=>item.senderId===speaker))))
        await commit({ assertOwner:assertCommitOwner }, async (messages, _conversations, deferred, domains) => {
          if(deferredLease)await deferred.verifyOwned(scope,deferredLease,clock())
          await commitKanataSqlitePreparedReply({
            scope, source: turn.source, conversationRevision: turn.conversation.revision, instanceId,
            expectedFingerprint: context.fingerprint, readCurrent: () => readContext(messages, instanceId, domains),
            messages, responseContent: response.content, bubbleLimit, clock, id, assertOwner:assertCommitOwner,
          })
          // Last actual reply and exact task terminal are one durable SQLite
          // commit; a refused terminal rolls back message/provenance too.
          if(deferredLease&&finalDeferred)await deferred.finishOwned(scope,deferredLease,clock(),true)
        })
        assertOwner()
        if(sameScope(scope,selected))messageRevision.value++
        responded.push(instanceId)
        if(finalDeferred){deferredSettled=true;break}
      }
      // Same explicit policy as the previous product runtime: only after a
      // real reply has committed, and at most two actual responding roles.
      // Acquire fresh owner-pinned operations; summary failure must never
      // turn a durable original reply or deferred terminal into a failure.
      for(const instanceId of responded.slice(0,2)){
        for(const organize of [candidate.organizeMemory,candidate.organizeSummary]){
          if(typeof organize!=='function')continue
          try{
            assertOwner()
            await organize({scope:{...scope,instanceId},
              options:{automatic:true,force:false},signal:abort.signal,completion,assertOwner})
          }catch{
            if(abort.signal.aborted||!isAvailable())break
            // Inspectable durable memory outcome belongs to its own task.
          }
        }
      }
      return { messageId: turn.source.id, turnId: turn.source.turnId, ...(deferredSettled&&{deferredSettled:true}) }

      /** @param {string} instanceId @returns {Promise<ReplyContext>} */
      async function replyContext(instanceId) {
        return candidate.withRepositories({ assertOwner }, async (messages, _conversations, deferred, domains) => {
          if(deferredLease)await deferred.verifyOwned(scope,deferredLease,clock())
          return readContext(messages, instanceId, domains)
        })
      }

      /** @param {Repository} messages @param {string} instanceId @param {Domains} domains @returns {Promise<ReplyContext>} */
      function readContext(messages, instanceId, domains) {
        return readKanataSqliteReplyContext({ scope, source: turn.source,
          conversationRevision: turn.conversation.revision, messages, domains, instanceId, lifeReaders, assertOwner })
      }

    } catch (failure) {
      const error = /** @type {Error & {code?:string, commitUnconfirmed?:boolean}} */ (failure)
      const commitUnconfirmed = !sourceSaved && error.commitUnconfirmed === true
      throw Object.assign(new Error(error.code ?? error.message), { code: error.code ?? error.message, sourceSaved,
        commitUnconfirmed, ...(commitUnconfirmed && pendingMessageId && { pendingMessageId }) })
    } finally { if (controller === abort) {controller = undefined;controllerOwner=undefined} }
  }

  /** @param {string} messageId @param {number} expectedRevision @param {{content:string,deleted:boolean}} change */
  const reviseMessage = async (messageId, expectedRevision, change) => {
    const request = owner(selected?.conversationId ?? '')
    const revised = await candidate.withRepositories(request, messages => messages.revise(request.scope, messageId, expectedRevision, change))
    request.assertOwner()
    schedulePoll(0)
    return revised
  }
  /** @param {string} conversationId @param {number | undefined} expectedRevision
   * @param {Partial<Pick<Conversation,'mode'|'replyLimits'|'replyTiming'>>} changes */
  function changeConversation(conversationId, expectedRevision, changes) {
    cancel()
    const request = owner(conversationId)
    return candidate.withRepositories(request, async (_messages, conversations, _deferred, domains) => {
      await conversations.updateChatSettings(request.scope, expectedRevision, changes, clock())
      const overview = await domains.chatView.summary(request.scope)
      if (!overview) throw new Error('CONVERSATION_UNAVAILABLE')
      if (changes.replyTiming?.enabled === false) schedulePoll(0)
      return overview.conversation
    })
  }
  /** @type {(conversationId:string,options:SendOptions)=>ReturnType<typeof send>} */
  const sendPublic=(conversationId,options)=>send(conversationId,options)
  return {
    revision, messageRevision, pendingReply, activate, owner, send:sendPublic, cancel, reviseMessage, runDue,runDueFor,
    isAvailable,
    createViewModel: () => createKanataChatViewModel({ revision, owner, read: candidate.withRepositories,
      load: candidate.loadConversationView, readMembers: candidate.readConversationMembers,
      readUsage: (request, cursor) => candidate.withDomains(request, domains => domains.usage.forConversation(request.scope, cursor)),
    }),
    /** @param {string} conversationId @param {()=>void} guard */
    previewArchive(conversationId,guard){
      const request=owner(conversationId)
      return candidate.withRepositories({assertOwner(){request.assertOwner();guard()}},messages=>messages.previewArchive(request.scope))
    },
    /** @param {string} conversationId @param {import('./contracts').KanataHistoryArchivePlan} plan @param {string} key @param {()=>void} guard */
    confirmArchive(conversationId,plan,key,guard){
      const request=owner(conversationId)
      cancel()
      return candidate.withRepositories({assertOwner(){request.assertOwner();guard()}},messages=>messages.confirmArchive(request.scope,plan,key))
    },
    /** @param {string} conversationId @param {string} text
     * @param {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataHistoryCursor|undefined} cursor
     * @param {()=>void} assertSearch */
    searchHistory(conversationId, text, cursor, assertSearch) {
      const request = owner(conversationId)
      return candidate.withRepositories({ assertOwner() { request.assertOwner(); assertSearch() } },
        messages => messages.searchHistory(request.scope, text, cursor))
    },
    /** @param {string} conversationId @param {'daily'|'roleplay'} mode */
    setMode: (conversationId, mode) => changeConversation(conversationId, undefined, { mode }),
    /** @param {string} conversationId @param {number} expected @param {NonNullable<Conversation['replyLimits']>} replyLimits */
    setGroupLimits: (conversationId, expected, replyLimits) => changeConversation(conversationId, expected, { replyLimits }),
    /** @param {string} conversationId @param {number} expected @param {NonNullable<Conversation['replyTiming']>} replyTiming */
    setReplyTiming: (conversationId, expected, replyTiming) => changeConversation(conversationId, expected, { replyTiming }),
    /** @param {string} conversationId */
    async cancelDeferred(conversationId) {
      const request = owner(conversationId)
      await candidate.withRepositories(request, (_messages, _conversations, deferred) => deferred.cancel(request.scope))
      request.assertOwner()
      pendingReply.value = null
    },
    async dispose() {
      disposed = true
      activate(null)
      stopInvalidation()
      stopAvailability()
      if (releaseOnDispose) await candidate.release()
    },
  }
}
