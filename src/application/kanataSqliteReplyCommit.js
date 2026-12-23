// @ts-check
import { splitKanataBubbles } from '../features/chat/domain/kanataConversation.js'

/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope} Scope */
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageRepository} Repository */
/** @typedef {import('../features/chat/domain/kanataTypes').Message} Message */
/** @typedef {Awaited<ReturnType<typeof import('./kanataSqliteReplyContext.js').readKanataSqliteReplyContext>>} ReplyContext */

/** @param {unknown} condition @param {string} code */
function requireCurrent(condition, code) {
  if (!condition) throw Object.assign(new Error(code), { code })
}

/** Existing M5 reply commit, separated for reuse within a future independently
 * authorized native transaction. Never authenticates or calls a model. The
 * caller must own a serialized write session, recompute the complete locked
 * context and preserve the repository's atomic provenance operation.
 * @param {{
 * scope:Scope, source:{id:string,revision:number,turnId:string}, conversationRevision:number,
 * instanceId:string, expectedFingerprint:string, readCurrent:()=>Promise<ReplyContext>,
 * messages:Repository, responseContent:string, bubbleLimit:number, clock:()=>number, id:()=>string,
 * assertOwner:()=>void
 * }} input
 */
export async function commitKanataSqlitePreparedReply({
  scope, source, conversationRevision, instanceId, expectedFingerprint, readCurrent,
  messages, responseContent, bubbleLimit, clock, id, assertOwner,
}) {
  assertOwner()
  requireCurrent(typeof expectedFingerprint === 'string' && /^[a-f0-9]{64}$/.test(expectedFingerprint), 'STALE_CONTEXT')
  const current = await readCurrent()
  assertOwner()
  requireCurrent(current.fingerprint === expectedFingerprint
    && current.prompt.conversationRevision === conversationRevision
    && !current.done.some(item => item.senderId === instanceId), 'STALE_CONTEXT')
  const latest = await messages.latestState(scope)
  assertOwner()
  const batchId = 'batch-' + id()
  const createdAt = Math.max(clock(), (latest?.createdAt ?? -1) + 1)
  const batch = splitKanataBubbles(responseContent, current.prompt.mode, bubbleLimit).map((content, ordinal) =>
    /** @type {Message} */ ({
      ...scope, id: 'message-' + batchId + '-' + ordinal, senderId: instanceId, senderNameSnapshot: current.name,
      senderType: 'character', role: 'assistant', content, createdAt, revision: 1, status: 'complete', batchId,
      turnId: source.turnId, replyToMessageId: source.id, replyToRevision: source.revision,
    }))
  assertOwner()
  await messages.insertReplyBatch(scope, {
    sourceId: source.id, sourceRevision: source.revision, conversationRevision,
    speakerId: instanceId, speakerRevision: Number(current.prompt.instanceRevision),
  }, batch, current.provenance)
  assertOwner()
  return { sourceId: source.id, batchId, messageIds: batch.map(message => message.id) }
}
