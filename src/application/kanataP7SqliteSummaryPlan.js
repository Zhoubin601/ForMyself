// @ts-check
// Actual bounded SQLite summary planning and completion candidate. No renderer
// registration, default provider, import/export or production authorization.
import {createKanataSqliteDomains} from '../features/chat/storage/sqlite/kanataSqliteDomains.js'
import {kanataMemoryPolicy} from '../features/chat/experience/kanataKnowledge.js'
import {buildKanataMemoryPrompt,parseKanataMemoryTaskResponse} from '../features/chat/experience/kanataMemory.js'
import {assertActor,conversationAccess,sourceConversation,requireSourceGrants,grantAllowed} from '../features/chat/storage/sqlite/kanataProvenance.js'
import {usageQueries} from '../features/chat/storage/sqlite/kanataUsageRepository.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {settleKanataP7NativeSummary} from './kanataP7NativeSummarySettlement.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
/** @typedef {{worldId:string,conversationId:string,instanceId:string}} Scope */
/** @typedef {{automatic:boolean,force:boolean}} Options */
/** @typedef {import('../features/chat/domain/kanataTypes').SourceRef} Ref */
/** @typedef {{id:string,revision:number,createdAt:number}} Entry */
/** @typedef {{worldId:string,conversationId:string,instanceId:string,taskId:string,attempt:number,leaseUntil:number}} Pin */
/** @typedef {import('../features/chat/domain/kanataTypes').BackgroundTask} Task */
/** @typedef {{operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} Base */
const PAGE=50,MAX_BODY=128000,MAX=Number.MAX_SAFE_INTEGER
const refused=()=>Object.assign(Error('P7_SQLITE_SUMMARY_REFUSED'),{code:'P7_SQLITE_SUMMARY_REFUSED'})
/** @param {unknown} value */
function need(value){if(!value)throw refused()}
/** @param {unknown} value */
const safe=value=>typeof value==='number'&&Number.isSafeInteger(value)&&value>=0
/** @param {unknown} error */
const denial=error=>error&&typeof error==='object'&&'code' in error&&['KANATA_SOURCE_STALE','KANATA_LIFE_PERMISSION_DENIED'].includes(String(error.code))
const ownerSql='SELECT user_id FROM dataset_metadata WHERE singleton=1'
// Read metadata, not body or sender name, before normalized full reply-chain
// source/remember proof. Direct denied life tags are filtered in SQLite first.
const metadataSql=`WITH args(world,conversation,actor,group_scope,anchor_time,anchor_id) AS (VALUES(?,?,?,?,?,?)),
  access(actor,group_scope,remember,share) AS (SELECT actor,group_scope,1,0 FROM args)
  SELECT m.id,m.revision,m.created_at FROM args JOIN messages m ON m.world_id=args.world AND m.conversation_id=args.conversation
  WHERE (m.created_at,m.id)<(args.anchor_time,args.anchor_id) AND m.status='complete' AND coalesce(m.deleted,0)=0
    AND NOT EXISTS (SELECT 1 FROM archived_message_marks a WHERE a.world_id=m.world_id AND a.conversation_id=m.conversation_id AND a.message_id=m.id)
    AND NOT EXISTS (SELECT 1 FROM message_life_sources s CROSS JOIN access WHERE s.world_id=m.world_id AND s.message_id=m.id AND NOT ${grantAllowed})
  ORDER BY m.created_at DESC,m.id DESC LIMIT 50`
const bodySql=`SELECT id,revision,role,sender_id,length(CAST(content AS BLOB)) AS bytes,
  CASE WHEN length(CAST(content AS BLOB))<=? THEN content END AS content
  FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND revision=? AND status='complete' AND coalesce(deleted,0)=0`
const taskSql="SELECT id,state,attempt,lease_until,not_before FROM background_tasks WHERE world_id=? AND kind='summary' AND idempotency_key=? LIMIT 2"
const pendingSql="SELECT 1 FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND started_at>=? AND purpose='summary' AND status='pending' LIMIT 1"
export const sqliteSummaryQueries={OWNER:ownerSql,METADATA:metadataSql,BODY:bodySql,TASK:taskSql,PENDING:pendingSql}

/** @template T @param {Base} base @param {(tx:Tx,operation:Operation)=>Promise<T>} action */
export async function pinned({operation,assertOwner},action){
  assertOwner()
  return operation.transaction(async raw=>{
    /** @type {Tx} */
    const tx={async query(sql,args){assertOwner();const rows=await raw.query(sql,args);assertOwner();return rows},
      async execute(sql,args){assertOwner();const result=await raw.execute(sql,args);assertOwner();return result}}
    /** @type {Operation} */
    const scoped={transaction:async work=>{assertOwner();const result=await work(tx);assertOwner();return result},health:()=>{throw refused()}}
    const result=await action(tx,scoped);assertOwner();return result
  })
}
/** @param {Scope} scope @param {Options} options */
export function validate(scope,options){
  need(scope&&Object.keys(scope).sort().join(',')==='conversationId,instanceId,worldId'&&Object.values(scope).every(validId)
    &&options&&Object.keys(options).sort().join(',')==='automatic,force'&&typeof options.automatic==='boolean'&&typeof options.force==='boolean')
}
/** @param {Tx} tx @param {Operation} scoped @param {Scope} scope @param {Options} options @param {Base['tools']} tools */
async function actualPlan(tx,scoped,scope,options,tools){
  validate(scope,options)
  const {worldId,conversationId,instanceId}=scope
  const domains=createKanataSqliteDomains(scoped,tools)
  const owners=await tx.query(ownerSql),world=await domains.worlds.get(worldId)
  need(owners.length===1&&world?.identity.userId===owners[0].user_id&&!world.world.archived)
  await assertActor(tx,worldId,instanceId)
  const access=await conversationAccess(tx,worldId,conversationId,instanceId)
  if(!access)throw refused()
  const policy=await domains.memories.policy(worldId)??kanataMemoryPolicy({},worldId)
  need(policy.worldId===worldId&&typeof policy.enabled==='boolean'&&safe(policy.recentMessages)&&policy.recentMessages>=2&&policy.recentMessages<=40
    &&safe(policy.summarizeAfter)&&policy.summarizeAfter>policy.recentMessages&&policy.summarizeAfter<=200&&safe(policy.revision)&&policy.revision>=1)
  if(options.automatic&&!policy.enabled)return null
  const threshold=options.force?policy.recentMessages+1:policy.summarizeAfter
  const retain=policy.recentMessages+80,required=Math.max(retain,threshold)
  /** @type {Entry[]} */
  const eligible=[]
  let count=0,anchorTime=MAX,anchorId='\uffff'
  outer:for(;;){
    const rows=await tx.query(metadataSql,[worldId,conversationId,instanceId,access.group?1:0,anchorTime,anchorId])
    need(rows.length<=PAGE)
    for(const row of rows){
      const entry={id:String(row.id),revision:Number(row.revision),createdAt:Number(row.created_at)}
      need(validId(entry.id)&&safe(entry.revision)&&entry.revision>=1&&safe(entry.createdAt))
      try{
        need(await sourceConversation(tx,worldId,{messageId:entry.id,revision:entry.revision})===conversationId)
        await requireSourceGrants(tx,{messageId:entry.id,revision:entry.revision},{worldId,instanceId,group:access.group,remember:true})
      }catch(error){if(denial(error))continue;throw error}
      count++;if(eligible.length<retain)eligible.push(entry)
      if(count>=required)break outer
    }
    if(rows.length<PAGE)break
    const last=rows[rows.length-1];anchorTime=Number(last.created_at);anchorId=String(last.id)
  }
  if(count<threshold||eligible.length<=policy.recentMessages)return null
  const selected=eligible.slice(policy.recentMessages).reverse()
  const sourceRefs=selected.map(row=>({messageId:row.id,revision:row.revision}))
  const idempotencyKey=JSON.stringify(['summary',conversationId,instanceId,sourceRefs,policy.revision])
  need(idempotencyKey.length<=64000)
  const existingRows=await tx.query(taskSql,[worldId,idempotencyKey]);need(existingRows.length<=1)
  const existing=existingRows[0]
  if(existing?.state==='succeeded')return null
  /** @type {Pick<import('../features/chat/domain/kanataTypes').Message,'id'|'revision'|'role'|'senderId'|'content'>[]} */
  const messages=[]
  let remaining=MAX_BODY
  for(const entry of selected){
    const rows=await tx.query(bodySql,[remaining,worldId,conversationId,entry.id,entry.revision]),row=rows[0]
    need(rows.length===1&&row.id===entry.id&&row.revision===entry.revision&&safe(row.bytes)
      &&Number(row.bytes)<=remaining&&typeof row.content==='string'&&validId(row.sender_id)&&['user','assistant'].includes(String(row.role)))
    const content=/** @type {string} */(row.content);remaining-=Number(row.bytes)
    need(new TextEncoder().encode(content).length===Number(row.bytes))
    messages.push({id:entry.id,revision:entry.revision,role:/** @type {'user'|'assistant'} */(row.role),senderId:String(row.sender_id),content})
  }
  const prompt=buildKanataMemoryPrompt({kind:'summary',messages})
  need(new TextEncoder().encode(prompt.map(m=>m.content).join('\n')).length<=MAX_BODY)
  const signature=sha256Text(JSON.stringify({scope:{worldId,conversationId,instanceId},options:{automatic:options.automatic,force:options.force},policy,sourceRefs,prompt}))
  return {scope,options,policy,sourceRefs,idempotencyKey,sourceRevision:Math.max(...sourceRefs.map(ref=>ref.revision)),prompt,signature,existing}
}
/** @param {ReturnType<typeof createKanataSqliteDomains>} domains @param {string} worldId @param {string} taskId @param {Ref[]} expected */
export async function proveTaskSources(domains,worldId,taskId,expected){
  const first=await domains.autonomy.taskSources(worldId,taskId),refs=[...first.entries]
  if(first.cursor){
    const second=await domains.autonomy.taskSources(worldId,taskId,first.cursor)
    need(!second.cursor);refs.push(...second.entries)
  }
  const tuple=(/** @type {Ref} */ ref)=>JSON.stringify([ref.messageId,ref.revision])
  need(refs.length===expected.length&&JSON.stringify(refs.map(tuple).sort())===JSON.stringify(expected.map(tuple).sort()))
}
/** Host read-only candidate preview, not exposed to renderer. @param {Base & {scope:Scope,options:Options}} input */
export async function previewKanataP7SqliteSummary(input){
  return pinned(input,(tx,scoped)=>actualPlan(tx,scoped,input.scope,input.options,input.tools))
}
/** @param {Base & {scope:Scope,options:Options}} input */
export async function beginKanataP7SqliteSummary(input){
  return pinned(input,async(tx,scoped)=>{
    const plan=await actualPlan(tx,scoped,input.scope,input.options,input.tools)
    if(!plan)return null
    const now=input.tools.clock();need(safe(now)&&now<=MAX-120000)
    const {worldId,conversationId,instanceId}=plan.scope
    const domains=createKanataSqliteDomains(scoped,input.tools)
    let taskId
    if(plan.existing){
      const old=plan.existing;need(validId(old.id)&&(old.state==='pending'||old.state==='failed'||(old.state==='running'&&Number(old.lease_until)<=now)))
      taskId=String(old.id)
      need((await tx.query(pendingSql,[worldId,conversationId,taskId,Number(old.not_before)])).length===0)
    }else{
      taskId=input.tools.id()
      /** @type {Task} */
      const draft={id:taskId,worldId,conversationId,instanceId,kind:'summary',state:'pending',attempt:0,leaseUntil:0,
        sourceRefs:plan.sourceRefs,idempotencyKey:plan.idempotencyKey,sourceRevision:plan.sourceRevision,notBefore:now,resultEventIds:[]}
      const task=await domains.autonomy.enqueue(draft);need(task.id===taskId)
    }
    const task=await domains.autonomy.claim(worldId,taskId,now,now+120000)
    need(task.id===taskId&&task.kind==='summary'&&task.state==='running'&&task.sourceCount===plan.sourceRefs.length
      &&task.conversationId===conversationId&&task.instanceId===instanceId&&task.leaseUntil===now+120000)
    await proveTaskSources(domains,worldId,taskId,plan.sourceRefs)
    return {pin:{worldId,conversationId,instanceId,taskId,attempt:task.attempt,leaseUntil:task.leaseUntil},
      signature:plan.signature,options:plan.options,prompt:plan.prompt}
  })
}
/** @typedef {NonNullable<Awaited<ReturnType<typeof beginKanataP7SqliteSummary>>>} Prepared */
/** @param {Tx} tx @param {Operation} scoped @param {Base} base @param {Prepared} prepared */
async function verify(tx,scoped,base,prepared){
  const {pin,options,signature}=prepared
  const {worldId,conversationId,instanceId,taskId,attempt,leaseUntil}=pin
  const plan=await actualPlan(tx,scoped,{worldId,conversationId,instanceId},options,base.tools)
  if(!plan)throw refused()
  need(plan.signature===signature&&JSON.stringify(plan.prompt)===JSON.stringify(prepared.prompt)&&base.tools.clock()<leaseUntil)
  const domains=createKanataSqliteDomains(scoped,base.tools)
  const header=await domains.autonomy.taskHeader(worldId,taskId)
  need(header?.state==='running'&&header.kind==='summary'&&header.attempt===attempt&&header.leaseUntil===leaseUntil
    &&plan.existing?.id===taskId&&(header.idempotencyKey===plan.idempotencyKey||header.idempotencyKey===null&&header.idempotencyKeyChunked===true)&&header.sourceCount===plan.sourceRefs.length
    &&header.conversationId===conversationId&&header.instanceId===instanceId)
  await proveTaskSources(domains,worldId,taskId,plan.sourceRefs)
  return {header,domains}
}
/** Independent owner-scoped actual summary readback, with no transport or
 * write. A stale/no-longer-authorized memory cannot be returned.
 * @param {Base & {scope:Scope,taskId:string}} input */
export async function readKanataP7SqliteSummaryOutcome(input){
  const {scope,taskId}=input,{worldId,conversationId,instanceId}=scope
  validate(scope,{automatic:false,force:false});need(validId(taskId))
  return pinned(input,async(tx,scoped)=>{
    const domains=createKanataSqliteDomains(scoped,input.tools)
    const owner=await tx.query(ownerSql),world=await domains.worlds.get(worldId)
    need(owner.length===1&&world?.identity.userId===owner[0].user_id&&!world.world.archived)
    const header=await domains.autonomy.taskHeader(worldId,taskId)
    need(header?.kind==='summary'&&header.state==='succeeded'&&header.conversationId===conversationId&&header.instanceId===instanceId
      &&header.resultMemoryCount===1&&header.resultEventCount===0&&header.sourceCount>0&&header.sourceCount<=80)
    const result=await domains.autonomy.taskResults(worldId,taskId,'memories')
    need(result.ids.length===1&&!result.cursor)
    const memoryId=result.ids[0],detail=await domains.memories.managedDetailFor(scope,memoryId)
    need(detail.canManage&&detail.status==='active'&&detail.layer==='L2'&&detail.key==='summary:'+taskId&&detail.content.length<=4000)
    const readback=await domains.memories.readPrompt(scope,memoryId,64000)
    const exact=JSON.parse(readback.promptJson)
    need(exact.id===memoryId&&exact.layer==='L2'&&exact.content===detail.content&&Array.isArray(exact.sourceRefs)&&exact.sourceRefs.length===header?.sourceCount)
    await proveTaskSources(domains,worldId,taskId,exact.sourceRefs)
    return {status:/** @type {const} */('succeeded'),taskId,memoryId,summary:detail.content,sourceCount:exact.sourceRefs.length}
  })
}
/** @typedef {import('../platform/ai/completionTypes').CompletionAttempt} Attempt */
/** @param {Tx} tx @param {Pin} pin @param {string} id @param {'pending'|'succeeded'|'failed'} status @param {'summary'|'memory'|'proactive'} [purpose] */
export async function usageProof(tx,pin,id,status,purpose='summary'){
  need(validId(id))
  const rows=await tx.query(usageQueries[0],[pin.worldId,id]),row=rows[0]
  need(rows.length===1&&row.id===id&&row.world_id===pin.worldId&&row.conversation_id===pin.conversationId&&row.instance_id===pin.instanceId
    &&row.turn_id===pin.taskId&&row.purpose===purpose&&row.status===status)
}
/** Recheck the exact current plan; if a pending ID is supplied, prove the
 * durable pending row in the same transaction before allowing dispatch.
 * @param {Base & {prepared:Prepared,pendingAttemptId?:string}} input */
export async function verifyKanataP7SqliteSummaryDispatch(input){
  return pinned(input,async(tx,scoped)=>{
    await verify(tx,scoped,input,input.prepared)
    if(input.pendingAttemptId!==undefined)await usageProof(tx,input.prepared.pin,input.pendingAttemptId,'pending')
    return {taskId:input.prepared.pin.taskId,signature:input.prepared.signature}
  })
}
/** Actual scoped accounting before or after a physical attempt. Terminal
 * accounting is allowed under the same owner after context changes, but it
 * cannot authorize summary text. Never invent a terminal without pending.
 * @param {Base & {prepared:Prepared,usage:Attempt}} input */
export async function recordKanataP7SqliteSummaryAttempt(input){
  const {prepared,usage}=input,pin=prepared.pin
  return pinned(input,async(tx,scoped)=>{
    const domains=createKanataSqliteDomains(scoped,input.tools)
    if(usage.status==='pending'){
      const {header}=await verify(tx,scoped,input,prepared);if(!header)throw refused()
      need((await tx.query(pendingSql,[pin.worldId,pin.conversationId,pin.taskId,header.notBefore])).length===0
        &&(await tx.query(usageQueries[0],[pin.worldId,usage.id])).length===0)
    }else await usageProof(tx,pin,usage.id,'pending')
    await domains.usage.record({...usage,worldId:pin.worldId,conversationId:pin.conversationId,instanceId:pin.instanceId,turnId:pin.taskId,purpose:'summary'})
    await usageProof(tx,pin,usage.id,usage.status)
    return {taskId:pin.taskId,attemptId:usage.id,status:usage.status}
  })
}
/** A single actual summary settlement in the exact running task transaction.
 * @param {Base & {prepared:Prepared,attemptId:string,response:string}} input */
export async function finishKanataP7SqliteSummary(input){
  const pin=input.prepared.pin
  return pinned(input,async(tx,scoped)=>{
    const {header}=await verify(tx,scoped,input,input.prepared);if(!header)throw refused()
    need((await tx.query(pendingSql,[pin.worldId,pin.conversationId,pin.taskId,header.notBefore])).length===0)
    await usageProof(tx,pin,input.attemptId,'succeeded')
    return settleKanataP7NativeSummary({pin,response:input.response,operation:scoped,assertOwner:input.assertOwner,tools:input.tools})
  })
}
/** Fixed exact running-task failure, never settles an unknown pending attempt
 * or rewrites a succeeded summary.
 * @param {Base & {prepared:Prepared}} input */
export async function failKanataP7SqliteSummary(input){
  const {worldId,conversationId,instanceId,taskId,attempt,leaseUntil}=input.prepared.pin
  return pinned(input,async(tx,scoped)=>{
    const domains=createKanataSqliteDomains(scoped,input.tools),header=await domains.autonomy.taskHeader(worldId,taskId)
    need(header?.kind==='summary'&&header.attempt===attempt
      &&header.conversationId===conversationId&&header.instanceId===instanceId&&header.resultMemoryCount===0&&header.resultEventCount===0)
    if(!header)throw refused()
    need((await tx.query(pendingSql,[worldId,conversationId,taskId,header.notBefore])).length===0)
    // Actual source revision transaction cancels the task itself. Do not
    // overwrite that authoritative terminal state or recreate the old task.
    if(header.state==='cancelled'&&header.leaseUntil===0&&header.errorCode==='SOURCE_REVISED')
      return {taskId,status:/** @type {const} */('cancelled')}
    need(header.state==='running'&&header.leaseUntil===leaseUntil)
    await domains.autonomy.failTask(worldId,taskId,{attempt,leaseUntil},'MEMORY_GENERATION_FAILED')
    const after=await domains.autonomy.taskHeader(worldId,taskId)
    need(after?.state==='failed'&&after.attempt===attempt&&after.leaseUntil===0&&after.resultMemoryCount===0&&after.resultEventCount===0)
    return {taskId,status:/** @type {const} */('failed')}
  })
}
/** Actual summary through the trusted injected completion client. Transport is
 * outside SQLite; stale/provider failure cannot publish memory.
 * @param {Base & {scope:Scope,options:Options,signal:AbortSignal,completion:typeof import('./aiClient.js').completeChat}} input */
export async function executeKanataP7SqliteSummary(input){
  input.assertOwner();if(input.signal.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})
  const prepared=await beginKanataP7SqliteSummary(input)
  if(!prepared)return {status:'not-needed'}
  const {pin}=prepared,{conversationId,taskId}=pin
  const assertLive=()=>{input.assertOwner();if(input.signal.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})}
  /** @type {string|null} */
  let pendingAttemptId=null
  /** @type {string|null} */
  let successfulAttemptId=null
  try{
    const response=await input.completion({messages:prepared.prompt,stream:false,maxTokens:2048,signal:input.signal,
      async beforeTransport(){assertLive();const pending=pendingAttemptId;if(!pending)throw refused();await verifyKanataP7SqliteSummaryDispatch({...input,prepared,pendingAttemptId:pending});assertLive()},
      async onAttempt(usage){
        input.assertOwner()
        if(usage.status==='pending'){assertLive();need(pendingAttemptId===null&&successfulAttemptId===null&&validId(usage.id))}
        else need(pendingAttemptId===usage.id&&(usage.status==='succeeded'||usage.status==='failed'))
        await recordKanataP7SqliteSummaryAttempt({...input,prepared,usage})
        if(usage.status==='pending')pendingAttemptId=usage.id
        else{pendingAttemptId=null;if(usage.status==='succeeded')successfulAttemptId=usage.id}
      },
    })
    assertLive()
    need(validId(response.attemptId)&&response.attemptId===successfulAttemptId&&pendingAttemptId===null)
    const saved=await finishKanataP7SqliteSummary({...input,prepared,attemptId:response.attemptId,response:response.content,assertOwner:assertLive})
    assertLive()
    if(saved.state!=='succeeded')return {status:/** @type {const} */('failed'),taskId}
    try{
      const proof=await readKanataP7SqliteSummaryOutcome({...input,taskId})
      const expected=parseKanataMemoryTaskResponse('summary',conversationId,response.content)[0]?.content
      assertLive();need(proof.summary===expected)
      return proof
    }catch{
      // A successful write is never repeated on a missing readback. The
      // same owner can later explicitly verify the exact task.
      assertLive();return {status:/** @type {const} */('unconfirmed'),taskId}
    }
  }catch(error){
    // Revoke means no write. A real unresolved pending attempt must not be
    // fabricated as failed or followed by another provider call.
    await failKanataP7SqliteSummary({...input,prepared}).catch(()=>{})
    throw error
  }
}
