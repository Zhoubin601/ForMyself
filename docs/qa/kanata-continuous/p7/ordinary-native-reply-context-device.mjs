// Signed disposable offline WebView only. The native worker supplies the
// authenticated source/speaker selection and a read-only fixed-ID query bridge.
// This asset calls the exact M5 context engine, never the model or a life store.
import { readKanataSqliteReplyContext } from '../../../../src/application/kanataSqliteReplyContext.js'
import { createKanataMessageRepository } from '../../../../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataSqliteDomains } from '../../../../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { sha256Text } from '../../../../src/shared/crypto/sha256Text.js'

function call(op, fields = {}) {
  const reply = JSON.parse(window.P7ReplyContextFixture.invoke(JSON.stringify({ op, ...fields })))
  if (reply?.ok !== true) throw Object.assign(new Error('P7_REPLY_CONTEXT_NATIVE_REFUSED'), { code: 'P7_REPLY_CONTEXT_NATIVE_REFUSED' })
  return reply.value
}

async function run() {
  const scope = call('scope')
  const current = () => call('current')
  const operation = {
    async transaction(action) {
      current()
      const result = await action({
        async query(sql, args = []) { return call('query', { id: sha256Text(sql), args }) },
        async execute() { throw Object.assign(new Error('P7_REPLY_CONTEXT_WRITE_DENIED'), { code: 'P7_REPLY_CONTEXT_WRITE_DENIED' }) },
      })
      current()
      return result
    },
  }
  const tools = { id: () => { throw new Error('P7_REPLY_CONTEXT_ID_DENIED') }, clock: () => 0 }
  const result = await readKanataSqliteReplyContext({
    scope: { worldId: scope.worldId, conversationId: scope.conversationId },
    source: { id: scope.sourceId, revision: scope.sourceRevision },
    conversationRevision: scope.conversationRevision, instanceId: scope.speakerId,
    messages: createKanataMessageRepository(operation, tools),
    domains: createKanataSqliteDomains(operation, tools),
    lifeReaders: {}, assertOwner: current,
  })
  // The exact M5 system prompt and source both came from the authenticated
  // fixture connection. Do not return prompt, body, names or any life content.
  const prompt = result.prompt.messages
  if (!prompt[0]?.content.includes('本世界规则：')
      || !prompt[0].content.includes('你自己的角色设定：')
      || !prompt[0].content.includes('可追溯的动态记忆')
      || !prompt[0].content.includes('原生验收许可设定')
      || !prompt[0].content.includes('原生验收许可记忆')
      || !prompt[0].content.includes('原生验收许可事件')
      || prompt[0].content.includes('原生验收禁止跨世界设定')
      || !prompt.some(row => row.role === 'user' && row.content.includes('原生完整上下文专项来源'))
      || !result.provenance.memories.some(row => row.id === 'p7-context-memory')
      || !result.provenance.events.some(row => row.id === 'p7-context-event')
      || !result.provenance.history.some(row => row.id === scope.sourceId && row.revision === scope.sourceRevision)) {
    throw Object.assign(new Error('P7_REPLY_CONTEXT_PROOF_MISMATCH'), { code: 'P7_REPLY_CONTEXT_PROOF_MISMATCH' })
  }
  current()
  call('finish', {
    fingerprint: result.fingerprint, sourceId: scope.sourceId, speakerId: scope.speakerId,
    historyCount: result.provenance.history.length, promptCount: prompt.length,
    memoryCount: result.provenance.memories.length, eventCount: result.provenance.events.length,
  })
}

run().catch(error => {
  const code = typeof error?.code === 'string' && /^[A-Z0-9_]{1,96}$/.test(error.code)
    ? error.code : 'P7_REPLY_CONTEXT_FIXTURE_FAILED'
  try { call('fail', { code }) } catch { /* The native worker will fail closed. */ }
})
