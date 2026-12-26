// @ts-check
// Shared actual proactive-contact context. The authenticated foreground
// runtime and signed native detached stages use exactly the same prompt,
// permitted knowledge, history and current source/lease proof.
import {buildKanataConversationContext} from '../features/chat/domain/kanataConversation.js'
import {readBoundedKnowledge} from './kanataSqliteSocialContext.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'
/** @typedef {ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>} Candidate */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataTaskHeader} Task */
/** @param {unknown} ok @param {string} code */
function need(ok,code){if(!ok)throw Object.assign(Error(code),{code})}
/** @param {{candidate:Pick<Candidate,'withDomains'>&Partial<Pick<Candidate,'withRepositories'>>,assertActive:()=>void,worldId:string,task:Task,lease:{attempt:number,leaseUntil:number},clock:()=>number}} options */
export async function readKanataSqliteContactContext({candidate,assertActive,worldId,task,lease,clock}){
  const instanceId=/** @type {string} */(task.instanceId),conversationId=/** @type {string} */(task.conversationId)
  need(instanceId&&conversationId,'CONTACT_TASK_UNAVAILABLE')
  const virtualMessage = {
    id: `contact-prompt-${task.id}`, worldId, conversationId, role: /** @type {const} */ ('user'),
    senderType: /** @type {const} */ ('user'), senderId: '',
    senderNameSnapshot: '',
    content: '系统主动联系任务（不是用户发言）：用自己的人格向用户发一段轻松、可自由忽略的问候。不得猜测未经提供的生活状态，不表达被冷落、等待痛苦或制造内疚；不能声称用户刚刚提出请求。',
    createdAt: task.notBefore, revision: 1, status: /** @type {const} */ ('complete'),
    turnId: task.id, batchId: task.id,
  }

  const promptInput = await candidate.withDomains({ assertOwner: assertActive }, async domains => {
    await domains.autonomy.verifyContactAttempt(worldId,task.id,lease,clock())
    const worldRecord = await domains.worlds.get(worldId)
    need(worldRecord && !worldRecord.world.archived && worldRecord.world.proactiveEnabled, 'CONTACT_EXPIRED')
    const actors = await domains.characters.promptActor(worldId, instanceId, false)
    const verified = await domains.events.context(worldId, { instanceId, group: false }, [instanceId])
    const relations = await domains.events.relationshipContext(worldId, { instanceId, group: false }, 24000)
    const knowledge = await readBoundedKnowledge(domains, { worldId, conversationId, instanceId }, '主动问候', 24000)
    const lifeGrants = await domains.autonomy.grantsForActor(worldId, instanceId)
    const conv = await domains.conversations.get({ worldId, conversationId })
    need(conv, 'CONTACT_TASK_UNAVAILABLE')
    return { worldRecord, actors, verified, relations, knowledge, lifeGrants, conv }
  })
  /** @type {import('../features/chat/domain/kanataTypes').Message[]} */
  const history = candidate.withRepositories
    ? await candidate.withRepositories({ assertOwner: assertActive }, messages =>
      messages.historyForSpeaker({ worldId, conversationId }, instanceId, 12))
    : []
  const vMsg = {
    ...virtualMessage,
    senderId: promptInput.worldRecord.identity.id,
    senderNameSnapshot: promptInput.worldRecord.identity.displayName,
  }
  const promptData = {
    ...promptInput.actors, worlds: [promptInput.worldRecord.world], identities: [promptInput.worldRecord.identity],
    messages: [...history, vMsg], conversations: [promptInput.conv], memoryPolicies: [],
    lifeGrants: promptInput.lifeGrants, relationships: promptInput.relations.relationships,
    events: [], effects: [], memories: [], lorebookEntries: [],
  }
  const built = buildKanataConversationContext(promptData, conversationId, instanceId, {
    repositoryHistory: true,
    historyMessageIds: [...history.map((/** @type {import('../features/chat/domain/kanataTypes').Message} */ m) => m.id), vMsg.id],
    repositoryKnowledge: {
      ...promptInput.knowledge, events: promptInput.verified.events,
      hiddenTargetIds: new Set([...promptInput.verified.hiddenTargetIds, ...promptInput.relations.hiddenTargetIds]),
    },
  })
  return { promptInput, history, built }
}
/** @param {Awaited<ReturnType<typeof readKanataSqliteContactContext>>} context */
export function contactContextSignature(context){
  return sha256Text(JSON.stringify([context.built.knowledgeSignature,context.built.instanceRevision,context.built.messages,context.built.lifeSources]))
}
