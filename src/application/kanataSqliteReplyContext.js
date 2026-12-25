// @ts-check
import { buildKanataConversationContext } from '../features/chat/domain/kanataConversation.js'
import { resolveKanataCharacter } from '../features/chat/domain/kanataManagementCore.js'
import { kanataMemoryPolicy, kanataMemoryRanker } from '../features/chat/experience/kanataKnowledge.js'
import { estimateKanataContextTokens } from '../features/chat/lorebook/kanataLorebook.js'
import { readKanataRoleLore } from '../features/chat/lorebook/kanataRoleLore.js'
import { createKanataBudgetSelection } from '../features/chat/domain/kanataBudgetSelection.js'
import { collectKanataLifeContext } from './kanataLifeContext.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'

/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope} Scope */
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageRepository} Repository */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataSqliteDomains} Domains */
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataReplyProvenance} Provenance */
/** @typedef {{prompt: ReturnType<typeof buildKanataConversationContext>, done: Awaited<ReturnType<Repository['completedReplies']>>, lifeSignature: string, name: string, provenance: Provenance, fingerprint: string}} ReplyContext */

/** @param {unknown} condition @param {string} code */
function requireCurrent(condition, code) {
  if (!condition) throw Object.assign(new Error(code), { code })
}

/** @template T @param {(afterId:string)=>Promise<{entries:T[],cursor:string|null}>} read @param {()=>void} assertOwner */
async function* knowledgeEntries(read, assertOwner) {
  let cursor = ''
  for (;;) {
    assertOwner()
    const page = await read(cursor)
    assertOwner()
    yield* page.entries
    if (page.cursor === null) return
    cursor = page.cursor
  }
}

/** @param {Domains} domains @param {Scope & {instanceId:string}} scope @param {string} text @param {number} contextBudget @param {()=>void} assertOwner */
async function readPromptKnowledge(domains, scope, text, contextBudget, assertOwner) {
  const score = kanataMemoryRanker(text)
  const rank = createKanataBudgetSelection(4000,
    (/** @type {{id:string,score:number}} */ a, /** @type {{id:string,score:number}} */ b) =>
      b.score - a.score || (a.id < b.id ? 1 : a.id > b.id ? -1 : 0))
  for await (const entry of knowledgeEntries(afterId => domains.memories.promptCandidates(scope, afterId), assertOwner)) {
    rank.offer({ id: entry.id, score: score(entry) }, estimateKanataContextTokens(entry.content) + 16)
  }
  const memories = []
  let remainingBytes = contextBudget - 2
  for (const { id } of rank.finish()) {
    if (memories.length) remainingBytes--
    assertOwner()
    const memory = await domains.memories.readPrompt(scope, id, remainingBytes)
    assertOwner()
    remainingBytes -= memory.promptBytes
    memories.push(memory)
  }
  assertOwner()
  const lorebook = await readKanataRoleLore(domains.lorebook, scope.worldId, scope.instanceId, text)
  assertOwner()
  return { memories, lorebook }
}

/** Read the full existing M5 chat prompt and provenance using already admitted
 * repository adapters. This module never authenticates, opens a DB, calls a
 * model, or writes a reply. Native callers need a pinned read session and must
 * re-read this complete proof inside their authorized commit boundary.
 * @param {{
 * scope: Scope, source: {id:string,revision:number}, conversationRevision:number,
 * instanceId:string, messages:Repository, domains:Domains,
 * lifeReaders:Parameters<typeof collectKanataLifeContext>[2], assertOwner:()=>void
 * }} input
 * @returns {Promise<ReplyContext>}
 */
export async function readKanataSqliteReplyContext({ scope, source, conversationRevision, instanceId,
  messages, domains, lifeReaders, assertOwner }) {
  assertOwner()
  const overview = await domains.chatView.summary(scope)
  assertOwner()
  const conversation = overview && { ...overview.conversation, worldId: scope.worldId, lastReadAt: overview.lastReadAt,
    participantIds: [instanceId] }
  if (!await domains.chatView.hasSpeaker(scope, instanceId)) throw new Error('SPEAKER_ACCESS_DENIED')
  assertOwner()
  if (!conversation || conversation.type === 'character' || conversation.revision !== conversationRevision) throw new Error('STALE_CONTEXT')
  const latest = await messages.latestState(scope, 'user')
  assertOwner()
  requireCurrent(latest && latest.id === source.id && latest.revision === source.revision && !latest.deleted && latest.status === 'complete', 'STALE_TURN')
  const done = await messages.completedReplies(scope, source.id)
  assertOwner()
  const savedPolicy = await domains.memories.policy(scope.worldId)
  assertOwner()
  const memoryPolicies = savedPolicy ? [savedPolicy] : []
  const policy = kanataMemoryPolicy({ memoryPolicies }, scope.worldId)
  const history = [...await messages.historyForSpeaker(scope, instanceId, policy.recentMessages)].reverse()
  assertOwner()
  requireCurrent(history.some(message => message.id === source.id && message.revision === source.revision
    && message.role === 'user'), 'STALE_TURN')
  const world = await domains.worlds.get(scope.worldId)
  assertOwner()
  if (!world || world.world.archived) throw new Error('CONVERSATION_UNAVAILABLE')
  requireCurrent(latest && latest.senderId === world.identity.id, 'STALE_TURN')
  const group = conversation.type === 'group'
  const actorScope = { instanceId, group }
  const verified = await domains.events.context(scope.worldId, actorScope, [instanceId])
  assertOwner()
  const relations = await domains.events.relationshipContext(scope.worldId, actorScope, policy.contextBudget)
  assertOwner()
  const actors = await domains.characters.promptActor(scope.worldId, instanceId, verified.hiddenTargetIds.has(instanceId))
  assertOwner()
  const text = history.slice(-3).map(message => message.content).join('\n')
  const knowledge = await readPromptKnowledge(domains, { ...scope, instanceId }, text, policy.contextBudget, assertOwner)
  const lifeGrants = await domains.autonomy.grantsForActor(scope.worldId, instanceId)
  assertOwner()
  const data = {
    ...actors, worlds: [world.world], identities: [world.identity], messages: history,
    conversations: [conversation], memoryPolicies, lifeGrants, relationships: relations.relationships,
    events: [], effects: [], memories: [], lorebookEntries: [],
  }
  // The prompt may combine several asynchronous module repositories. An
  // actor's once-read grant array is not permission to open a later source
  // after a different reader yields. Use the same admitted SQL lease to
  // recheck the full grant revision set and exact conversation/speaker scope.
  const grantSignature = (/** @type {typeof lifeGrants} */ grants) =>
    JSON.stringify([...grants].sort((a,b)=>a.id.localeCompare(b.id)))
  const admittedGrants=grantSignature(lifeGrants)
  const assertLifeAuthority=async()=>{
    assertOwner()
    const current=await domains.chatView.summary(scope)
    assertOwner()
    requireCurrent(current&&!current.world.archived&&current.conversation.type===conversation.type
      &&current.conversation.revision===conversationRevision,'STALE_CONTEXT')
    requireCurrent(await domains.chatView.hasSpeaker(scope,instanceId),'SPEAKER_ACCESS_DENIED')
    assertOwner()
    const grants=await domains.autonomy.grantsForActor(scope.worldId,instanceId)
    assertOwner()
    requireCurrent(grantSignature(grants)===admittedGrants,'LIFE_PERMISSION_REVISED')
  }
  const scopedReaders=Object.fromEntries(Object.entries(lifeReaders).filter(([,reader])=>typeof reader==='function').map(([key,reader])=>[key,async()=>{
    await assertLifeAuthority();assertOwner()
    const value=await reader()
    await assertLifeAuthority();assertOwner()
    return value
  }]))
  const life = await collectKanataLifeContext(data, { worldId: scope.worldId, instanceId, group }, scopedReaders, assertOwner)
  if(Object.keys(scopedReaders).length)await assertLifeAuthority()
  assertOwner()
  const prompt = buildKanataConversationContext(data, scope.conversationId, instanceId, {
    repositoryHistory: true, lifeEntries: life.entries, lifeSources: life.lifeSources,
    repositoryKnowledge: { ...knowledge, events: verified.events,
      hiddenTargetIds: new Set([...verified.hiddenTargetIds, ...relations.hiddenTargetIds]) },
  })
  /** @param {{id:string,revision:number}} entry */
  const reference = ({ id, revision }) => ({ id, revision })
  const provenance = { recentMessages: policy.recentMessages, history: history.map(reference),
    memories: knowledge.memories.map(reference), events: verified.events.map(reference), life: life.lifeSources }
  const name = resolveKanataCharacter(data, instanceId).name
  // Bind the exact scope, source and every input/output component used by the
  // actual completion and CAS, including all provenance, not just row counts.
  // The digest is only a comparison value; it is never an authorization token.
  const fingerprint = sha256Text(JSON.stringify([
    'kanata-sqlite-reply-context-v1', scope.worldId, scope.conversationId,
    source.id, source.revision, instanceId, conversationRevision, prompt.messages,
    prompt.mode, prompt.knowledgeSignature, prompt.instanceRevision, prompt.conversationRevision,
    prompt.lifeSources, life.signature, name, done.map(({ id, revision, senderId }) => [id, revision, senderId]),
    provenance,
  ]))
  assertOwner()
  return { prompt, done, lifeSignature: life.signature, name, provenance, fingerprint }
}
