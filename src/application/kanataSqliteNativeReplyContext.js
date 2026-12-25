// Shared detached offline native worker computation. No fixture data, network,
// key, or caller SQL; the native worker independently fences every operation.
import { commitKanataSqlitePreparedReply } from './kanataSqliteReplyCommit.js'
import { commitKanataSqliteGroupFixtureBatch } from './kanataSqliteGroupReplyBatch.js'
import { readKanataSqliteGroupRoleContext } from './kanataSqliteGroupRoleContext.js'
import { readKanataSqliteGroupReplyPlan } from './kanataSqliteGroupReplyPlan.js'
import { readKanataSqliteReplyContext } from './kanataSqliteReplyContext.js'
import { createKanataMessageRepository } from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataSqliteDomains } from '../features/chat/storage/sqlite/kanataSqliteDomains.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'
import { splitKanataBubbles } from '../features/chat/domain/kanataConversation.js'

function call(op, fields = {}) {
  const reply = JSON.parse(window.P7ReplyContextFixture.invoke(JSON.stringify({ op, ...fields })))
  if (reply?.ok !== true) throw Object.assign(new Error('P7_REPLY_CONTEXT_NATIVE_REFUSED'), { code: 'P7_REPLY_CONTEXT_NATIVE_REFUSED' })
  return reply.value
}

async function run(verifyFixture, fixtureContent) {
  const scope = call('scope')
  const current = () => call('current')
  const groupCommit = scope.mode === 'group-commit-fixture'
  const groupRoleCommit = scope.mode === 'group-role-commit'
  const committing = scope.mode === 'commit' || scope.mode === 'commit-ui' || groupCommit || groupRoleCommit
  const ui = scope.mode === 'prepare-ui' || scope.mode === 'commit-ui'
  const groupPlan = scope.mode === 'group-plan'
  const groupRole = scope.mode === 'group-role-prepare' || groupRoleCommit
  if (!ui && !groupPlan && !groupCommit && !groupRole && typeof verifyFixture !== 'function') throw Object.assign(new Error('P7_REPLY_CONTEXT_MODE_DENIED'), { code:'P7_REPLY_CONTEXT_MODE_DENIED' })
  const operation = {
    async transaction(action) {
      current()
      const result = await action({
        async query(sql, args = []) { return call('query', { id: sha256Text(sql), args }) },
        async execute(sql, args = []) {
          if (!committing) throw Object.assign(new Error('P7_REPLY_CONTEXT_WRITE_DENIED'), { code: 'P7_REPLY_CONTEXT_WRITE_DENIED' })
          return call('execute', { id: sha256Text(sql), args })
        },
      })
      current()
      return result
    },
  }
  const tools = { id: () => { throw new Error('P7_REPLY_CONTEXT_ID_DENIED') }, clock: () => 0 }
  const messages = createKanataMessageRepository(operation, tools)
  const domains = createKanataSqliteDomains(operation, tools)
  if (groupRole) {
    const readRole=()=>readKanataSqliteGroupRoleContext({
      scope: {worldId:scope.worldId,conversationId:scope.conversationId},
      source:{id:scope.sourceId,revision:scope.sourceRevision},conversationRevision:scope.conversationRevision,
      messages,domains,assertOwner:current,plan:scope.groupPlan,prefix:scope.groupPrefix,
    })
    const {instanceId,context}=await readRole()
    current()
    if(groupRoleCommit){
      if(context.fingerprint!==scope.expectedFingerprint||typeof scope.responseContent!=='string'||!scope.responseContent.trim()||scope.responseContent.length>4000)throw Error('P7_GROUP_ROLE_STALE')
      const saved=await commitKanataSqlitePreparedReply({
        scope:{worldId:scope.worldId,conversationId:scope.conversationId},
        source:{id:scope.sourceId,revision:scope.sourceRevision,turnId:scope.groupPlan.turnId},
        conversationRevision:scope.conversationRevision,instanceId,expectedFingerprint:scope.expectedFingerprint,
        readCurrent:async()=>{const role=await readRole();if(role.instanceId!==instanceId)throw Error('P7_GROUP_ROLE_STALE');return role.context},
        messages,responseContent:scope.responseContent,bubbleLimit:1,clock:()=>scope.replyCreatedAt,id:()=>scope.replySeed,assertOwner:current,
      })
      if(saved.sourceId!==scope.sourceId||saved.messageIds.length!==1||saved.messageIds[0]!=='message-batch-'+scope.replySeed+'-0')throw Error('P7_GROUP_ROLE_RECEIPT_REFUSED')
      current()
      call('finishGroupRoleCommit',{speakerId:instanceId,fingerprint:context.fingerprint,messageId:saved.messageIds[0],normalizedContent:splitKanataBubbles(scope.responseContent,context.prompt.mode,1)[0]})
    }else call('finishGroupRole', {speakerId:instanceId,fingerprint:context.fingerprint,messages:context.prompt.messages})
    return
  }
  if (groupCommit) {
    const batch = await commitKanataSqliteGroupFixtureBatch({
      scope: { worldId: scope.worldId, conversationId: scope.conversationId },
      source: { id: scope.sourceId, revision: scope.sourceRevision },
      conversationRevision: scope.conversationRevision, messages, domains, assertOwner: current,
      expectedFingerprint: scope.expectedFingerprint, seed: scope.replySeed,
      clock: () => scope.replyCreatedAt,
    })
    current()
    call('finishGroupBatch', { batch })
    return
  }
  if (groupPlan) {
    const plan = await readKanataSqliteGroupReplyPlan({
      scope: { worldId: scope.worldId, conversationId: scope.conversationId },
      source: { id: scope.sourceId, revision: scope.sourceRevision },
      conversationRevision: scope.conversationRevision, messages, domains, assertOwner: current,
    })
    current()
    call('finishGroupPlan', { plan })
    return
  }
  const readCurrent = () => readKanataSqliteReplyContext({
    scope: { worldId: scope.worldId, conversationId: scope.conversationId },
    source: { id: scope.sourceId, revision: scope.sourceRevision },
    conversationRevision: scope.conversationRevision, instanceId: scope.speakerId,
    messages, domains, lifeReaders: {}, assertOwner: current,
  })
  const result = await readCurrent()
  // The exact M5 prompt comes from the authenticated connection. Only the
  // native UI preparation path may return the bounded prompt to its owner.
  const prompt = result.prompt.messages
  if (!ui) verifyFixture(scope, result, prompt)
  current()
  let replyId, normalizedContent
  if (committing) {
    const responseContent = ui ? scope.responseContent : fixtureContent
    if (ui) [normalizedContent] = splitKanataBubbles(responseContent,result.prompt.mode,1)
    const saved = await commitKanataSqlitePreparedReply({
      scope: { worldId: scope.worldId, conversationId: scope.conversationId },
      source: { id: scope.sourceId, revision: scope.sourceRevision, turnId: scope.turnId },
      conversationRevision: scope.conversationRevision, instanceId: scope.speakerId,
      expectedFingerprint: scope.expectedFingerprint, readCurrent, messages,
      responseContent, bubbleLimit: 1,
      clock: () => scope.replyCreatedAt, id: () => scope.replySeed, assertOwner: current,
    })
    if (saved.sourceId !== scope.sourceId || saved.messageIds.length !== 1
        || saved.messageIds[0] !== 'message-batch-' + scope.replySeed + '-0') throw new Error('P7_REPLY_CONTEXT_COMMIT_MISMATCH')
    replyId = saved.messageIds[0]
  }
  call('finish', {
    fingerprint: result.fingerprint, sourceId: scope.sourceId, speakerId: scope.speakerId,
    historyCount: result.provenance.history.length, promptCount: prompt.length,
    memoryCount: result.provenance.memories.length, eventCount: result.provenance.events.length,
    ...(committing && { replyId }),
    ...(ui && (committing ? { normalizedContent } : { promptMessages: prompt })),
  })
}

export function runNativeReplyContext({ verifyFixture, fixtureContent } = {}) {
  return run(verifyFixture, fixtureContent).catch(error => {
    const code = typeof error?.code === 'string' && /^[A-Z0-9_]{1,96}$/.test(error.code)
      ? error.code : 'P7_REPLY_CONTEXT_FIXTURE_FAILED'
    try { call('fail', { code }) } catch { /* The native worker will fail closed. */ }
  })
}
