import { splitKanataBubbles } from '../features/chat/domain/kanataConversation.js'

// Shared application-level provider orchestration. It cannot authorize native
// access: callers must supply an already authenticated, lifecycle-fenced session.
// Deliberately no default provider, endpoint, key, legacy storage or retry path.
/** @param {{execute: (module: string, command: unknown) => Promise<any>, complete: (options: import('../platform/ai/completionTypes').CompletionOptions) => Promise<{content:string,attemptId:string}>, scope: {worldId:string,conversationId:string,sourceId:string}, signal: AbortSignal, current: ()=>boolean, beforeCommit: ()=>void, onReceipt: (id:string)=>void}} options */
export async function runKanataP7NativeFullReply({ execute, complete, scope, signal, current, beforeCommit, onReceipt }) {
  const { worldId, conversationId, sourceId } = scope
  const bound = { worldId, conversationId }
  const check = () => {
    if (signal.aborted || !current()) throw new Error('ABORTED')
  }
  const call = async command => {
    check()
    const result = await execute('chat', command)
    check()
    if (result?.worldId !== worldId || result?.conversationId !== conversationId) throw new Error('P7_NATIVE_REPLY_SCOPE')
    return result
  }
  check()
  const prepared = await call({ type: 'prepareFullReply', ...bound, sourceId })
  if (prepared.sourceId !== sourceId || !prepared.ticket || !Array.isArray(prepared.messages)) throw new Error('P7_NATIVE_REPLY_SCOPE')
  let pending = null, succeeded = null, count = 0, recording = false, refused = false
  const seen = new Set()
  const result = await complete({ messages: prepared.messages, signal, stream: true,
    onAttempt: async attempt => {
      // Treat the provider callback as an ordered handoff, not as permission
      // for network work or a different native scope. A failure is sticky.
      if (refused || recording || succeeded) { refused = true; throw new Error('P7_PROVIDER_USAGE_REFUSED') }
      recording = true
      try {
        check()
        const { id, status } = attempt
        if (typeof id !== 'string' || !id) throw new Error('P7_PROVIDER_USAGE_REFUSED')
        if (status === 'pending') {
          if (pending || seen.has(id) || ++count > 2) throw new Error('P7_PROVIDER_USAGE_REFUSED')
        } else if (!pending || pending !== id || !['succeeded','failed'].includes(status)) {
          throw new Error('P7_PROVIDER_USAGE_REFUSED')
        }
        const recorded = await call({type:'recordFullReplyAttempt', ...bound, ticket:prepared.ticket, attemptJson:JSON.stringify(attempt)})
        if (refused || recorded.attemptId !== id || recorded.status !== status) throw new Error('P7_PROVIDER_USAGE_REFUSED')
        if (status === 'pending') { pending = id; seen.add(id) }
        else { pending = null; if (status === 'succeeded') succeeded = id }
      } catch (error) { refused = true; throw error }
      finally { recording = false }
    },
  })
  check()
  if (refused || recording || pending || !succeeded || result.attemptId !== succeeded) throw new Error('P7_PROVIDER_USAGE_REFUSED')
  if (typeof result.content !== 'string' || !result.content.trim() || result.content.length > 4000) throw new Error('P7_NATIVE_REPLY_OUTPUT_LIMIT')
  // Once dispatched, a missing receipt is ambiguous. The caller must retain
  // uncertainty even when the native session or readback is revoked.
  beforeCommit()
  const receipt = await call({type:'commitFullReply', ...bound, ticket:prepared.ticket, responseContent:result.content})
  if (receipt.sourceId !== sourceId || !receipt.messageId) throw new Error('P7_NATIVE_REPLY_SCOPE')
  onReceipt(receipt.messageId)
  const page = await call({type:'readConversation', ...bound})
  const row = page.messages.find(message => message.id === receipt.messageId)
  // The trusted native transaction already rechecks the exact pinned mode and
  // its normalized stored content. The renderer does not receive that mode;
  // accept only the two exact M5 single-bubble normalizations, not arbitrary text.
  const expected = ['daily','roleplay'].map(mode => splitKanataBubbles(result.content, mode, 1)[0])
  return { page, verified: row?.role === 'assistant' && !row.truncated && expected.includes(row.text) }
}
