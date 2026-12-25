// @ts-check
// Native-owned, ordered group reply continuation. No re-selection after a
// partial batch; an unrecognized prefix or revoked owner always fails closed.
import { sha256Text } from '../shared/crypto/sha256Text.js'
import { kanataReplyLimits } from '../features/chat/domain/groupReplyLimits.js'
import { readKanataSqliteGroupReplyPlan } from './kanataSqliteGroupReplyPlan.js'
import { readKanataSqliteReplyContext } from './kanataSqliteReplyContext.js'
/** @typedef {Parameters<typeof readKanataSqliteGroupReplyPlan>[0]} PlanInput */
/** @typedef {Awaited<ReturnType<typeof readKanataSqliteGroupReplyPlan>>} Plan */
/** @typedef {{speakerId:string,messageId:string}} Receipt */
/** @param {unknown} condition */
function need(condition){if(!condition)throw Object.assign(new Error('P7_GROUP_ROLE_STALE'),{code:'P7_GROUP_ROLE_STALE'})}

/** The plan and prefix must be retained by the authenticated native owner,
 * never supplied by an untrusted renderer. A fresh plan is recomputed before
 * the first role; a partial batch is never allowed to select new speakers.
 * @param {PlanInput & {plan:Plan,prefix:readonly Receipt[]}} input */
export async function readKanataSqliteGroupRoleContext(input){
  const {scope,source,conversationRevision,messages,domains,assertOwner,plan,prefix}=input
  assertOwner()
  need(plan&&Array.isArray(plan.speakers)&&Array.isArray(prefix)
    &&plan.worldId===scope.worldId&&plan.conversationId===scope.conversationId
    &&plan.sourceId===source.id&&plan.sourceRevision===source.revision
    &&plan.conversationRevision===conversationRevision
    &&prefix.length<plan.speakers.length&&plan.speakers.length<=plan.maxSpeakers
    &&plan.speakers.length<=plan.maxMessages&&new Set(plan.speakers).size===plan.speakers.length)
  // Canonical key order is fixed explicitly. A JSON object reordered by a
  // native parser needs the same comparison bytes as the original plan.
  const fields={worldId:plan.worldId,conversationId:plan.conversationId,conversationRevision:plan.conversationRevision,
    sourceId:plan.sourceId,sourceRevision:plan.sourceRevision,turnId:plan.turnId,sourceTextHash:plan.sourceTextHash,
    previousSpeaker:plan.previousSpeaker,speakers:plan.speakers,maxSpeakers:plan.maxSpeakers,maxMessages:plan.maxMessages}
  need(sha256Text(JSON.stringify(fields))===plan.fingerprint)
  need(prefix.every((row,index)=>row.speakerId===plan.speakers[index]&&typeof row.messageId==='string'&&row.messageId.length>0)
    &&new Set(prefix.map(row=>row.messageId)).size===prefix.length)
  const overview=await domains.chatView.summary(scope);assertOwner()
  if(!overview||overview.world.archived||overview.conversation.type!=='group'||overview.conversation.revision!==conversationRevision)throw Error('P7_GROUP_ROLE_STALE')
  const limits=kanataReplyLimits(overview.conversation)
  need(limits.maxSpeakers===plan.maxSpeakers&&limits.maxMessages===plan.maxMessages)
  const saved=await messages.retrySource(scope,source.id);assertOwner()
  need(saved&&saved.role==='user'&&saved.revision===source.revision&&saved.turnId===plan.turnId&&sha256Text(saved.content)===plan.sourceTextHash)
  for(const id of plan.speakers){need(await domains.chatView.hasSpeaker(scope,id));assertOwner()}
  if(prefix.length===0){
    const fresh=await readKanataSqliteGroupReplyPlan(input)
    need(fresh.fingerprint===plan.fingerprint)
  }
  const latest=await messages.latestState(scope);assertOwner()
  need(latest&&!latest.deleted&&latest.status==='complete'&&latest.id===(prefix.at(-1)?.messageId??source.id))
  const instanceId=plan.speakers[prefix.length]
  const context=await readKanataSqliteReplyContext({scope,source,conversationRevision,instanceId,messages,domains,lifeReaders:{},assertOwner})
  // Completed rows are exact ordered prefix (query order is not trusted).
  need(context.done.length===prefix.length&&prefix.every(row=>context.done.some(done=>done.id===row.messageId&&done.senderId===row.speakerId&&done.revision===1)))
  assertOwner()
  return {instanceId,context}
}
