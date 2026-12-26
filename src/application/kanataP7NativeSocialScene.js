// @ts-check
// Host candidate for discrete native-owned social scene stages. No renderer
// registration, provider, network, endpoint, credentials or product admission.
// Only a signed native worker may retain the state, prepared digest and prefix.
import {createKanataSqliteDomains} from '../features/chat/storage/sqlite/kanataSqliteDomains.js'
import {createKanataConversationRepository} from '../features/chat/storage/sqlite/kanataConversationRepository.js'
import {createKanataDeferredReplyRepository} from '../features/chat/storage/sqlite/kanataDeferredReplyRepository.js'
import {createKanataMessageRepository} from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import {createKanataSocialContextLease} from './kanataSqliteSocialContext.js'
import {usageQueries} from '../features/chat/storage/sqlite/kanataUsageRepository.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'

/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataSqliteDomains} Domains */
/** @typedef {import('../platform/ai/completionTypes').CompletionAttempt} Attempt */
/** @typedef {NonNullable<Awaited<ReturnType<Domains['autonomy']['planSocial']>>>} Plan */
/** @typedef {Awaited<ReturnType<Domains['autonomy']['beginSocial']>>} Begun */
/** @typedef {{worldId:string,ownerId:string,plan:Plan,begun:Begun,configDigest:string}} State */
/** @typedef {{speakerId:string,contextDigest:string,attemptId:string,content:string}} Accepted */
/** @typedef {{state:State,prefix:Accepted[]}} Current */
/** @typedef {{stage:'begin',worldId:string,worldRevision:number,watermark:number} |
 * ({stage:'prepare'|'complete'|'outcome'|'fail'} & Current) |
 * ({stage:'pending'|'settle',speakerId:string,contextDigest:string,attempt:Attempt,dispatchReceipt?:string} & Current) |
 * ({stage:'dispatch'|'accept',speakerId:string,contextDigest:string,attemptId:string,content?:string} & Current)} Request */
const refusal=()=>Error('P7_NATIVE_SOCIAL_SCENE_REFUSED')
/** @param {unknown} value */
function need(value){if(!value)throw refusal()}
/** @param {unknown} n */
const safe=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=0
/** @param {unknown} value */
const validDigest=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
/** @param {Attempt} attempt */
function validAttempt(attempt){
  need(attempt&&Object.keys(attempt).sort().join(',')==='errorCode,estimatedInputTokens,estimatedOutputTokens,finishReason,finishedAt,id,model,officialProvider,startedAt,status,transport,usage')
  need(validId(attempt.id)&&/^[a-zA-Z0-9._:/-]{1,100}$/.test(attempt.model)&&typeof attempt.officialProvider==='boolean'
    &&attempt.transport==='json'&&safe(attempt.startedAt)&&safe(attempt.estimatedInputTokens)&&safe(attempt.estimatedOutputTokens)
    &&attempt.estimatedInputTokens<=128000&&attempt.estimatedOutputTokens<=1024*1024
    &&typeof attempt.errorCode==='string'&&attempt.errorCode.length<=128&&typeof attempt.finishReason==='string'&&attempt.finishReason.length<=128)
  if(attempt.status==='pending'){
    need(attempt.finishedAt===null&&attempt.usage===null&&attempt.errorCode===''&&attempt.finishReason===''&&attempt.estimatedOutputTokens===0)
  }else{
    need((attempt.status==='failed'||attempt.status==='succeeded')&&safe(attempt.finishedAt)&&Number(attempt.finishedAt)>=attempt.startedAt
      &&(attempt.status==='failed'?attempt.errorCode.length>0:attempt.errorCode===''))
    if(attempt.usage!==null){
      const u=attempt.usage
      need(Object.keys(u).sort().join(',')==='cacheHitTokens,completionTokens,promptTokens'
        &&safe(u.promptTokens)&&safe(u.completionTokens)&&(u.cacheHitTokens===null||safe(u.cacheHitTokens)))
    }
  }
}
const ownerSql='SELECT user_id FROM dataset_metadata WHERE singleton=1'
const outstandingSql="SELECT id FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND instance_id=? AND started_at>=? AND purpose='world' AND status IN ('pending','succeeded') LIMIT 1"
const outcomeTaskSql=`SELECT t.state,t.kind,t.attempt,t.not_before,t.idempotency_key,t.conversation_id,
  t.metadata_json,e.id AS event_id,e.status AS event_status,e.kind AS event_kind,e.visibility,e.effective_at,e.revision
  FROM background_tasks t JOIN task_result_events r ON r.world_id=t.world_id AND r.task_id=t.id
  JOIN world_events e ON e.world_id=r.world_id AND e.id=r.event_id WHERE t.world_id=? AND t.id=? LIMIT 2`
const outcomeMessagesSql=`SELECT m.id,m.sender_id,m.revision,m.status,substr(m.content,1,4001) AS preview,m.created_at
  FROM task_sources ts JOIN event_sources es ON es.world_id=ts.world_id AND es.message_id=ts.message_id AND es.message_revision=ts.message_revision
  JOIN messages m ON m.world_id=ts.world_id AND m.id=ts.message_id AND m.revision=ts.message_revision
  WHERE ts.world_id=? AND ts.task_id=? AND es.event_id=? AND m.conversation_id=? AND m.turn_id=ts.task_id
    AND m.batch_id=ts.task_id AND m.role='assistant' AND m.status='complete' AND coalesce(m.deleted,0)=0 ORDER BY m.created_at,m.rowid LIMIT 3`
const failureTaskSql=`SELECT t.state,t.kind,t.attempt,t.not_before,t.lease_until,t.idempotency_key,t.conversation_id,t.error_code,t.metadata_json,
  EXISTS(SELECT 1 FROM task_result_events r WHERE r.world_id=t.world_id AND r.task_id=t.id) AS has_event,
  EXISTS(SELECT 1 FROM task_sources r WHERE r.world_id=t.world_id AND r.task_id=t.id) AS has_source
  FROM background_tasks t WHERE t.world_id=? AND t.id=?`
const failurePendingSql="SELECT 1 FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND started_at>=? AND purpose='world' AND status='pending' LIMIT 1"
const failureMessageSql="SELECT 1 FROM messages WHERE world_id=? AND conversation_id=? AND turn_id=? AND created_at>=? LIMIT 1"
export const nativeSocialSceneQueries={OWNER:ownerSql,ATTEMPT:usageQueries[0],OUTSTANDING:outstandingSql,OUTCOME_TASK:outcomeTaskSql,OUTCOME_MESSAGES:outcomeMessagesSql,FAIL_TASK:failureTaskSql,FAIL_PENDING:failurePendingSql,FAIL_MESSAGE:failureMessageSql}

/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string}} input */
export async function runKanataP7NativeSocialScene({request,operation,assertOwner,now,id}){
  assertOwner();need(request&&safe(now))
  // Exactly one bounded SQLite transaction per stage; no transport runs here.
  return operation.transaction(async raw=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const tx={
      async query(sql,args){assertOwner();const rows=await raw.query(sql,args);assertOwner();return rows},
      async execute(sql,args){assertOwner();const result=await raw.execute(sql,args);assertOwner();return result},
    }
    /** @type {Operation} */
    const scoped={transaction:async fn=>{assertOwner();const value=await fn(tx);assertOwner();return value},health:()=>{throw refusal()}}
    const tools={clock:()=>now,id}
    const domains=createKanataSqliteDomains(scoped,tools)
    const messages=createKanataMessageRepository(scoped,tools)
    /** @type {Parameters<typeof createKanataSocialContextLease>[0]['candidate']} */
    const candidate={
      async withDomains(opts,fn){opts.assertOwner?.();const result=await fn(domains);opts.assertOwner?.();return result},
      async withRepositories(opts,fn){opts.assertOwner?.();const result=await fn(messages,createKanataConversationRepository(scoped),createKanataDeferredReplyRepository(scoped),domains);opts.assertOwner?.();return result},
    }
    const owners=await tx.query(ownerSql);const ownerId=String(owners[0]?.user_id??'')
    need(owners.length===1&&validId(ownerId))
    if(request.stage==='begin'){
      const {worldId,worldRevision,watermark}=request
      need(Object.keys(request).sort().join(',')==='stage,watermark,worldId,worldRevision'&&validId(worldId)&&safe(worldRevision)&&safe(watermark))
      const world=await domains.worlds.get(worldId)
      need(world?.identity.userId===ownerId&&world.world.revision===worldRevision&&world.world.lastSimulatedAt===watermark&&world.world.autonomyEnabled&&!world.world.archived)
      const plan=await domains.autonomy.planSocial(worldId,now)
      if(!plan)return {stage:'begin',status:'not-ready',worldId}
      const config=await domains.autonomy.readConfig(worldId)
      const begun=await domains.autonomy.beginSocial(plan,now)
      need(begun.task.worldId===worldId&&begun.task.kind==='world'&&begun.task.state==='running'&&begun.task.idempotencyKey===plan.idempotencyKey)
      assertOwner()
      return {stage:'begin',status:'ready',state:{worldId,ownerId,plan,begun,configDigest:sha256Text(JSON.stringify(config))}}
    }
    const requestKeys=Object.keys(request).sort().join(',')
    const shape={
      prepare:'prefix,stage,state',complete:'prefix,stage,state',outcome:'prefix,stage,state',fail:'prefix,stage,state',
      pending:'attempt,contextDigest,prefix,speakerId,stage,state',
      dispatch:'attemptId,contextDigest,prefix,speakerId,stage,state',
      accept:'attemptId,content,contextDigest,prefix,speakerId,stage,state',
      settle:request.stage==='settle'&&request.dispatchReceipt!==undefined?'attempt,contextDigest,dispatchReceipt,prefix,speakerId,stage,state':'attempt,contextDigest,prefix,speakerId,stage,state',
    }
    need(requestKeys===shape[request.stage])
    if(request.stage==='pending'||request.stage==='settle')validAttempt(request.attempt)
    const {state,prefix}=request
    need(state&&Object.keys(state).sort().join(',')==='begun,configDigest,ownerId,plan,worldId'
      &&state.ownerId===ownerId&&validId(state.worldId)&&validDigest(state.configDigest)&&Array.isArray(prefix)&&prefix.length<=2)
    const {worldId,plan,begun}=state
    const {task,lease}=begun
    const conversationId=/** @type {string} */(task.conversationId)
    need(plan.worldId===worldId&&task.worldId===worldId&&validId(task.id)&&validId(conversationId)
      &&task.kind==='world'&&task.state==='running'&&task.idempotencyKey===plan.idempotencyKey
      &&lease.attempt===task.attempt&&lease.leaseUntil===task.leaseUntil&&plan.social.participantIds.length===2
      &&plan.social.participantIds.every(validId)&&new Set(plan.social.participantIds).size===2)
    const world=await domains.worlds.get(worldId);need(world?.identity.userId===ownerId)
    const speaker=plan.social.participantIds[prefix.length]
    const ids=new Set()
    /** @param {string} attemptId @param {string} speakerId @param {'pending'|'succeeded'|'failed'} status */
    const requireAttempt=async(attemptId,speakerId,status)=>{
      need(validId(attemptId)&&validId(speakerId))
      const rows=await tx.query(usageQueries[0],[worldId,attemptId]);const row=rows[0]
      need(rows.length===1&&row.world_id===worldId&&row.id===attemptId&&row.conversation_id===conversationId
        &&row.instance_id===speakerId&&row.turn_id===task.id&&row.purpose==='world'&&row.status===status)
      return row
    }
    /** @param {string} attemptId @param {string} digest */
    const dispatchReceipt=(attemptId,digest)=>sha256Text(JSON.stringify([ownerId,worldId,task.id,conversationId,
      lease.attempt,lease.leaseUntil,speaker,attemptId,digest]))
    // Fixed terminal failure of the exact running attempt; no retry, no
    // fabricated usage settlement. Require all real pending accounting settled,
    // the original lease tuple and no generated source/event/message.
    if(request.stage==='fail'){
      const check=async(status)=>{
        const rows=await tx.query(failureTaskSql,[worldId,task.id]),row=rows[0]
        need(rows.length===1&&row.state===status&&row.kind==='world'&&row.attempt===lease.attempt&&row.not_before===task.notBefore
          &&row.lease_until===(status==='running'?lease.leaseUntil:0)&&row.idempotency_key===plan.idempotencyKey
          &&row.conversation_id===conversationId&&row.has_event===0&&row.has_source===0
          &&(status==='running'||row.error_code==='SOCIAL_GENERATION_FAILED'))
        const meta=JSON.parse(String(row.metadata_json))
        need(meta.social&&meta.social.windowTaskId===plan.social.windowTaskId&&meta.social.date===plan.social.date
          &&meta.social.location===plan.social.location&&meta.social.effectiveAt===plan.social.effectiveAt
          &&JSON.stringify(meta.social.participantIds)===JSON.stringify(plan.social.participantIds))
        need((await tx.query(failurePendingSql,[worldId,conversationId,task.id,task.notBefore])).length===0
          &&(await tx.query(failureMessageSql,[worldId,conversationId,task.id,task.notBefore])).length===0)
      }
      await check('running')
      await domains.autonomy.failTask(worldId,task.id,lease,'SOCIAL_GENERATION_FAILED')
      await check('failed');assertOwner()
      return {stage:'fail',worldId,conversationId,taskId:task.id,status:'failed'}
    }
    // Independently read the exact committed receipt without rerunning the
    // social workflow, even after the original lease has expired.
    if(request.stage==='outcome'){
      need(prefix.length===2)
      const rows=await tx.query(outcomeTaskSql,[worldId,task.id]);const row=rows[0]
      need(rows.length===1&&row.state==='succeeded'&&row.kind==='world'&&row.attempt===lease.attempt&&row.not_before===task.notBefore
        &&row.idempotency_key===plan.idempotencyKey&&row.conversation_id===conversationId
        &&row.event_status==='committed'&&row.event_kind==='note'&&row.visibility==='participants'&&row.effective_at===plan.social.effectiveAt
        &&row.revision===2&&validId(row.event_id))
      const meta=JSON.parse(String(row.metadata_json))
      need(meta.social&&meta.social.windowTaskId===plan.social.windowTaskId&&meta.social.date===plan.social.date
        &&meta.social.location===plan.social.location&&meta.social.effectiveAt===plan.social.effectiveAt
        &&JSON.stringify(meta.social.participantIds)===JSON.stringify(plan.social.participantIds))
      const eventId=String(row.event_id),stored=await tx.query(outcomeMessagesSql,[worldId,task.id,eventId,conversationId])
      need(stored.length===2)
      for(let index=0;index<2;index++){
        const accepted=prefix[index],message=stored[index]
        need(accepted&&Object.keys(accepted).sort().join(',')==='attemptId,content,contextDigest,speakerId'
          &&accepted.speakerId===plan.social.participantIds[index]&&validDigest(accepted.contextDigest)&&!ids.has(accepted.attemptId)
          &&typeof accepted.content==='string'&&accepted.content.length<=4000&&message.sender_id===accepted.speakerId
          &&message.revision===1&&message.status==='complete'&&message.preview===accepted.content.trim()
          &&validId(message.id)&&safe(message.created_at))
        ids.add(accepted.attemptId)
        await requireAttempt(accepted.attemptId,accepted.speakerId,'succeeded')
      }
      assertOwner()
      return {stage:'outcome',worldId,conversationId,taskId:task.id,eventId,status:'succeeded',messageIds:stored.map(m=>String(m.id))}
    }
    // An observed terminal usage is accounting, not authority to store model
    // text. Even if the scene changed during transport, settle the native-owned
    // pending attempt; only accept/complete below can authorize the text.
    if(request.stage==='settle'){
      need(prefix.length<2&&request.speakerId===speaker&&validDigest(request.contextDigest)
        &&['failed','succeeded'].includes(request.attempt?.status))
      const status=request.attempt.status
      if(status==='succeeded')need(request.dispatchReceipt===dispatchReceipt(request.attempt.id,request.contextDigest))
      await requireAttempt(request.attempt.id,speaker,'pending')
      await domains.usage.record({...request.attempt,worldId,conversationId,instanceId:speaker,turnId:task.id,purpose:'world'})
      await requireAttempt(request.attempt.id,speaker,/** @type {'failed'|'succeeded'} */(status))
      return {stage:'settle',status,attemptId:request.attempt.id,speakerId:speaker,contextDigest:request.contextDigest}
    }
    const config=await domains.autonomy.readConfig(worldId)
    need(sha256Text(JSON.stringify(config))===state.configDigest)
    /** @type {Parameters<typeof createKanataSocialContextLease>[0]['replies']} */
    const replies=[]
    const authority=await createKanataSocialContextLease({candidate,assertActive:assertOwner,clock:()=>now,worldId,plan,begun,replies})
    for(const [index,accepted] of prefix.entries()){
      need(accepted&&Object.keys(accepted).sort().join(',')==='attemptId,content,contextDigest,speakerId'
        &&accepted.speakerId===plan.social.participantIds[index]&&!ids.has(accepted.attemptId)&&validDigest(accepted.contextDigest))
      ids.add(accepted.attemptId)
      await requireAttempt(accepted.attemptId,accepted.speakerId,'succeeded')
      const ctx=await authority.prepare(accepted.speakerId)
      need(sha256Text(ctx.signature)===accepted.contextDigest)
      await authority.acceptReply(accepted.speakerId,accepted.content)
    }
    if(request.stage==='complete'){
      need(Object.keys(request).sort().join(',')==='prefix,stage,state'&&prefix.length===2)
      await authority.verifyPrepared()
      const saved=await domains.autonomy.completeSocial(worldId,task.id,lease,replies,now,{
        recipients:authority.allRecipients,worldRevision:config.world.revision,policyRevision:config.policy.revision,plan,
      })
      assertOwner();return {stage:'complete',worldId,conversationId,taskId:task.id,eventId:saved.eventId,status:saved.task.state}
    }
    need(prefix.length<2&&validId(speaker))
    const ctx=await authority.prepare(speaker)
    const digest=sha256Text(ctx.signature)
    need(new TextEncoder().encode(ctx.messages.map(message=>message.content).join('\n')).length<=128000)
    await authority.verifyPrepared()
    if(request.stage==='prepare'){
      need(Object.keys(request).sort().join(',')==='prefix,stage,state')
      return {stage:'prepare',worldId,conversationId,taskId:task.id,speakerId:speaker,index:prefix.length,contextDigest:digest,messages:ctx.messages}
    }
    if(!('speakerId' in request))throw refusal()
    need(request.speakerId===speaker&&request.contextDigest===digest)
    if(request.stage==='pending'){
      need(request.attempt?.status==='pending'&&validId(request.attempt.id)&&!ids.has(request.attempt.id)&&safe(request.attempt.startedAt)&&request.attempt.startedAt>=task.notBefore)
      need((await tx.query(usageQueries[0],[worldId,request.attempt.id])).length===0)
      need((await tx.query(outstandingSql,[worldId,conversationId,task.id,speaker,task.notBefore])).length===0)
      await domains.usage.record({...request.attempt,worldId,conversationId,instanceId:speaker,turnId:task.id,purpose:'world'})
      await requireAttempt(request.attempt.id,speaker,'pending')
      return {stage:'pending',status:'pending',attemptId:request.attempt.id,speakerId:speaker,contextDigest:digest}
    }
    if(request.stage==='dispatch'){
      need(!ids.has(request.attemptId));await requireAttempt(request.attemptId,speaker,'pending')
      return {stage:'dispatch',status:'ready',attemptId:request.attemptId,speakerId:speaker,contextDigest:digest,dispatchReceipt:dispatchReceipt(request.attemptId,digest)}
    }
    if(request.stage==='accept'){
      need(!ids.has(request.attemptId)&&typeof request.content==='string')
      await requireAttempt(request.attemptId,speaker,'succeeded')
      await authority.acceptReply(speaker,/** @type {string} */(request.content))
      return {stage:'accept',accepted:{speakerId:speaker,contextDigest:digest,attemptId:request.attemptId,content:request.content}}
    }
    throw refusal()
  })
}
