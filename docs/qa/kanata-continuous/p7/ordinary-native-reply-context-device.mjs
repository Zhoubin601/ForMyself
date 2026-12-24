// Signed disposable offline WebView only. The native worker supplies the
// authenticated source/speaker selection and a read-only fixed-ID query bridge.
// This asset calls the exact M5 context engine, never the model or a life store.
import { commitKanataSqlitePreparedReply } from '../../../../src/application/kanataSqliteReplyCommit.js'
import { readKanataSqliteReplyContext } from '../../../../src/application/kanataSqliteReplyContext.js'
import { createKanataMessageRepository } from '../../../../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataSqliteDomains } from '../../../../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { sha256Text } from '../../../../src/shared/crypto/sha256Text.js'
import { splitKanataBubbles } from '../../../../src/features/chat/domain/kanataConversation.js'

function call(op, fields = {}) {
  const reply = JSON.parse(window.P7ReplyContextFixture.invoke(JSON.stringify({ op, ...fields })))
  if (reply?.ok !== true) throw Object.assign(new Error('P7_REPLY_CONTEXT_NATIVE_REFUSED'), { code: 'P7_REPLY_CONTEXT_NATIVE_REFUSED' })
  return reply.value
}

async function run() {
  const scope = call('scope')
  const current = () => call('current')
  const committing = scope.mode === 'commit' || scope.mode === 'commit-ui'
  const ui = scope.mode === 'prepare-ui' || scope.mode === 'commit-ui'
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
  const readCurrent = () => readKanataSqliteReplyContext({
    scope: { worldId: scope.worldId, conversationId: scope.conversationId },
    source: { id: scope.sourceId, revision: scope.sourceRevision },
    conversationRevision: scope.conversationRevision, instanceId: scope.speakerId,
    messages, domains, lifeReaders: {}, assertOwner: current,
  })
  const result = await readCurrent()
  // The exact M5 system prompt and source both came from the authenticated
  // fixture connection. Do not return prompt, body, names or any life content.
  const prompt = result.prompt.messages
  if (!ui && (!prompt[0]?.content.includes('本世界规则：')
      || !prompt[0].content.includes('你自己的角色设定：')
      || !prompt[0].content.includes('可追溯的动态记忆')
      || !prompt[0].content.includes('原生验收许可设定')
      || !prompt[0].content.includes('原生验收许可记忆')
      || !prompt[0].content.includes('原生验收许可事件')
      || prompt[0].content.includes('原生验收禁止跨世界设定')
      || !prompt.some(row => row.role === 'user' && row.content.includes('原生完整上下文专项来源'))
      || !result.provenance.memories.some(row => row.id === 'p7-context-memory')
      || !result.provenance.events.some(row => row.id === 'p7-context-event')
      || !result.provenance.history.some(row => row.id === scope.sourceId && row.revision === scope.sourceRevision))) {
    throw Object.assign(new Error('P7_REPLY_CONTEXT_PROOF_MISMATCH'), { code: 'P7_REPLY_CONTEXT_PROOF_MISMATCH' })
  }
  current()
  let replyId, normalizedContent
  if (committing) {
    const responseContent = ui ? scope.responseContent : '原生完整上下文合成回复'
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

run().catch(error => {
  const code = typeof error?.code === 'string' && /^[A-Z0-9_]{1,96}$/.test(error.code)
    ? error.code : 'P7_REPLY_CONTEXT_FIXTURE_FAILED'
  try { call('fail', { code }) } catch { /* The native worker will fail closed. */ }
})
