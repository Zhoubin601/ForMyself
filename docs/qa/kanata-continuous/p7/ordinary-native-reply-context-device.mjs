// Signed test-only fixture assertions. The application asset never includes these.
import { runNativeReplyContext } from '../../../../src/application/kanataSqliteNativeReplyContext.js'
function verifyFixture(scope, result, prompt) {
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
}
void runNativeReplyContext({ verifyFixture, fixtureContent:'原生完整上下文合成回复' })
