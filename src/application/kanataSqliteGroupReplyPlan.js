// @ts-check
// Read-only starting plan for a fresh group turn. Intended for the authenticated
// native worker, not a renderer grant. No model call, write or retry authorization.
import { kanataReplyLimits } from '../features/chat/domain/groupReplyLimits.js'
import { selectKanataSqliteSpeakers } from './kanataSqliteSpeakerSelection.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope} Scope */
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageRepository} Repository */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataSqliteDomains} Domains */
/** @param {unknown} value */
const requirePlan=value=>{if(!value)throw Object.assign(new Error('P7_GROUP_PLAN_REFUSED'),{code:'P7_GROUP_PLAN_REFUSED'})}

/** A fresh source must still be newest and not have completed replies. A
 * subsequent speaker will need a new per-speaker context proof after earlier
 * replies commit; this function never reselects an interrupted partial batch.
 * @param {{scope:Scope,source:{id:string,revision:number},conversationRevision:number,
 * messages:Repository,domains:Domains,assertOwner:()=>void}} input */
export async function readKanataSqliteGroupReplyPlan({scope,source,conversationRevision,messages,domains,assertOwner}){
  assertOwner()
  const overview=await domains.chatView.summary(scope)
  assertOwner()
  const conversation=overview?.conversation
  if(!conversation||conversation.type!=='group'||conversation.revision!==conversationRevision||overview?.world.archived)throw Error('P7_GROUP_PLAN_REFUSED')
  const world=await domains.worlds.get(scope.worldId)
  assertOwner()
  if(!world||world.world.archived)throw Error('P7_GROUP_PLAN_REFUSED')
  const user=await messages.latestState(scope,'user')
  assertOwner()
  const newest=await messages.latestState(scope)
  assertOwner()
  requirePlan(user&&newest&&user.id===source.id&&newest.id===source.id&&user.revision===source.revision
    &&newest.revision===source.revision&&user.senderId===world.identity.id&&!user.deleted&&user.status==='complete')
  const previous=await messages.latestState(scope,'assistant')
  assertOwner()
  const saved=await messages.retrySource(scope,source.id)
  assertOwner()
  if(!saved||saved.role!=='user'||saved.senderId!==world.identity.id||saved.revision!==source.revision
    ||!saved.content.trim()||saved.content.length>8000)throw Error('P7_GROUP_PLAN_REFUSED')
  const done=await messages.completedReplies(scope,source.id)
  assertOwner()
  requirePlan(done.length===0)
  const limits=kanataReplyLimits(conversation)
  const speakers=await selectKanataSqliteSpeakers(domains.chatView,scope,'group',world.identity.displayName,
    saved.content,limits.maxSpeakers,previous?.senderId,assertOwner)
  requirePlan(speakers.length>0&&speakers.length<=limits.maxSpeakers
    &&new Set(speakers).size===speakers.length)
  for(const id of speakers){
    requirePlan(await domains.chatView.hasSpeaker(scope,id));assertOwner()
  }
  // If callers later prepare per-speaker context, retain this exact selected
  // order and source. Include conversation revision and previous speaker in
  // the proof; no source text, prompt or raw card is returned by the planner.
  const plan={worldId:scope.worldId,conversationId:scope.conversationId,conversationRevision,
    sourceId:source.id,sourceRevision:source.revision,turnId:saved.turnId,sourceTextHash:sha256Text(saved.content),
    previousSpeaker:previous?.senderId??null,speakers:[...speakers],maxSpeakers:limits.maxSpeakers,maxMessages:limits.maxMessages}
  assertOwner()
  return Object.freeze({...plan,speakers:Object.freeze(plan.speakers),fingerprint:sha256Text(JSON.stringify(plan))})
}
