// @ts-check
// Actual L3 extraction using the existing product policy, source/lease and
// memory repository. This is distinct from L2 summary and never auto-confirms facts.
import {createKanataSqliteDomains} from '../features/chat/storage/sqlite/kanataSqliteDomains.js'
import {kanataMemoryPolicy} from '../features/chat/experience/kanataKnowledge.js'
import {buildKanataMemoryPrompt,parseKanataMemoryTaskResponse} from '../features/chat/experience/kanataMemory.js'
import {assertActor,conversationAccess,sourceConversation,requireSourceGrants} from '../features/chat/storage/sqlite/kanataProvenance.js'
import {usageQueries} from '../features/chat/storage/sqlite/kanataUsageRepository.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {pinned,validate,proveTaskSources,usageProof,sqliteSummaryQueries} from './kanataP7SqliteSummaryPlan.js'
/** @typedef {Parameters<typeof pinned>[0]} Base */
/** @typedef {Parameters<typeof validate>[0]} Scope */
/** @typedef {Parameters<typeof validate>[1]} Options */
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
/** @typedef {{id:string,revision:number,createdAt:number}} Entry */
/** @typedef {import('../features/chat/domain/kanataTypes').SourceRef} Ref */
/** @typedef {import('../platform/ai/completionTypes').CompletionAttempt} Attempt */
const MAX=Number.MAX_SAFE_INTEGER,MAX_BODY=128000
const refused=()=>Object.assign(Error('P7_SQLITE_MEMORY_REFUSED'),{code:'P7_SQLITE_MEMORY_REFUSED'})
/** @param {unknown} value */
const need=value=>{if(!value)throw refused()}
/** @param {unknown} value */
const safe=value=>typeof value==='number'&&Number.isSafeInteger(value)&&value>=0
/** @param {unknown} error */
const denial=error=>error&&typeof error==='object'&&'code' in error&&['KANATA_SOURCE_STALE','KANATA_LIFE_PERMISSION_DENIED'].includes(String(error.code))
const lastSql="SELECT id FROM background_tasks WHERE world_id=? AND conversation_id=? AND instance_id=? AND kind='memory' AND state='succeeded' ORDER BY rowid DESC LIMIT 1"
const coveredSql=`SELECT m.id,m.revision,m.created_at FROM messages m WHERE m.world_id=? AND m.conversation_id=? AND m.id=?
  AND m.status='complete' AND coalesce(m.deleted,0)=0 AND NOT EXISTS
  (SELECT 1 FROM archived_message_marks a WHERE a.world_id=m.world_id AND a.conversation_id=m.conversation_id AND a.message_id=m.id)`
const importantSql=`SELECT CASE WHEN role='user' AND (instr(content,'约定')>0 OR instr(content,'喜欢')>0
  OR instr(content,'重要')>0 OR instr(content,'记住')>0 OR instr(content,'记得')>0 OR instr(content,'偏好')>0
  OR instr(content,'承诺')>0) THEN 1 ELSE 0 END AS important FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND revision=?
  AND status='complete' AND coalesce(deleted,0)=0`
const taskSql="SELECT id,state,attempt,lease_until,not_before FROM background_tasks WHERE world_id=? AND kind='memory' AND idempotency_key=? LIMIT 2"
const pendingSql="SELECT 1 FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND started_at>=? AND purpose='memory' AND status='pending' LIMIT 1"
const memorySourceSql='SELECT 1 FROM memory_sources WHERE world_id=? AND memory_id=? AND message_id=? AND message_revision=?'
export const sqliteMemoryPlanQueries={LAST:lastSql,COVERED:coveredSql,IMPORTANT:importantSql,TASK:taskSql,PENDING:pendingSql,MEMORY_SOURCE:memorySourceSql}
/** @param {Entry} a @param {Entry} b */
const newer=(a,b)=>a.createdAt>b.createdAt||a.createdAt===b.createdAt&&a.id>b.id
/** @param {Record<string,unknown>} row @returns {Entry} */
function entry(row){const result={id:String(row.id),revision:Number(row.revision),createdAt:Number(row.created_at)}
  need(validId(result.id)&&safe(result.revision)&&result.revision>=1&&safe(result.createdAt));return result}
/** @param {Tx} tx @param {Scope} scope @param {boolean} group @param {Entry} row */
async function authorized(tx,scope,group,row){
  try{
    need(await sourceConversation(tx,scope.worldId,{messageId:row.id,revision:row.revision})===scope.conversationId)
    await requireSourceGrants(tx,{messageId:row.id,revision:row.revision},{worldId:scope.worldId,instanceId:scope.instanceId,group,remember:true})
    return true
  }catch(error){if(denial(error))return false;throw error}
}
/** @param {Tx} tx @param {Operation} operation @param {Scope} scope @param {Options} options @param {Base['tools']} tools */
async function actualPlan(tx,operation,scope,options,tools){
  validate(scope,options)
  const {worldId,conversationId,instanceId}=scope,domains=createKanataSqliteDomains(operation,tools)
  const owners=await tx.query(sqliteSummaryQueries.OWNER),world=await domains.worlds.get(worldId)
  need(owners.length===1&&world?.identity.userId===owners[0].user_id&&!world.world.archived)
  await assertActor(tx,worldId,instanceId)
  const access=await conversationAccess(tx,worldId,conversationId,instanceId);if(!access)throw refused()
  const policy=await domains.memories.policy(worldId)??kanataMemoryPolicy({},worldId)
  need(policy.worldId===worldId&&typeof policy.enabled==='boolean'&&safe(policy.extractAfter)&&policy.extractAfter>=2&&policy.extractAfter<=100&&safe(policy.revision)&&policy.revision>=1)
  if(options.automatic&&!policy.enabled)return null
  // The legacy watermark is the latest still-authorized message covered by
  // the last succeeded task. A revision change to an older covered source is fresh too.
  const [last]=await tx.query(lastSql,[worldId,conversationId,instanceId])
  /** @type {Entry|null} */
  let watermark=null
  /** @type {Map<string,Entry>} */
  const fresh=new Map()
  if(last){
    need(validId(last.id))
    const refs=await domains.autonomy.taskSources(worldId,String(last.id))
    need(!refs.cursor&&refs.entries.length<=32)
    for(const ref of refs.entries){
      const [raw]=await tx.query(coveredSql,[worldId,conversationId,ref.messageId])
      if(!raw)continue
      const row=entry(raw);if(!await authorized(tx,scope,access.group,row))continue
      if(!watermark||newer(row,watermark))watermark=row
      if(row.revision!==ref.revision)fresh.set(row.id,row)
    }
  }
  /** @type {Entry[]} */
  const selected=[]
  let anchorTime=MAX,anchorId='\uffff'
  outer:for(;;){
    const rows=await tx.query(sqliteSummaryQueries.METADATA,[worldId,conversationId,instanceId,access.group?1:0,anchorTime,anchorId])
    need(rows.length<=50)
    for(const raw of rows){
      const row=entry(raw)
      if(!await authorized(tx,scope,access.group,row))continue
      if(selected.length<32)selected.push(row)
      if(!watermark||newer(row,watermark))fresh.set(row.id,row)
      if(selected.length===32&&(options.force||fresh.size>=policy.extractAfter||watermark&&!newer(row,watermark)))break outer
    }
    if(rows.length<50)break
    const lastRow=entry(rows.at(-1)??{});anchorTime=lastRow.createdAt;anchorId=lastRow.id
  }
  if(!selected.length)return null
  if(!options.force&&fresh.size<policy.extractAfter){
    let important=false
    for(const row of fresh.values()){
      const [value]=await tx.query(importantSql,[worldId,conversationId,row.id,row.revision])
      need(value&&[0,1].includes(Number(value.important)));if(value.important===1){important=true;break}
    }
    if(!important)return null
  }
  selected.reverse()
  const sourceRefs=selected.map(row=>({messageId:row.id,revision:row.revision}))
  const idempotencyKey=JSON.stringify(['memory',conversationId,instanceId,sourceRefs,policy.revision])
  need(idempotencyKey.length<=64000)
  const old=await tx.query(taskSql,[worldId,idempotencyKey]);need(old.length<=1)
  const existing=old[0];if(existing?.state==='succeeded')return null
  /** @type {Pick<import('../features/chat/domain/kanataTypes').Message,'id'|'revision'|'role'|'senderId'|'content'>[]} */
  const messages=[]
  let remaining=MAX_BODY
  for(const row of selected){
    const rows=await tx.query(sqliteSummaryQueries.BODY,[remaining,worldId,conversationId,row.id,row.revision]),body=rows[0]
    need(rows.length===1&&body.id===row.id&&body.revision===row.revision&&safe(body.bytes)&&Number(body.bytes)<=remaining
      &&typeof body.content==='string'&&validId(body.sender_id)&&['user','assistant'].includes(String(body.role)))
    const content=/** @type {string} */(body.content);remaining-=Number(body.bytes)
    need(new TextEncoder().encode(content).length===Number(body.bytes))
    messages.push({id:row.id,revision:row.revision,role:/** @type {'user'|'assistant'} */(body.role),senderId:String(body.sender_id),content})
  }
  const prompt=buildKanataMemoryPrompt({kind:'memory',messages})
  need(new TextEncoder().encode(prompt.map(m=>m.content).join('\n')).length<=MAX_BODY)
  const signature=sha256Text(JSON.stringify({scope:{worldId,conversationId,instanceId},options:{automatic:options.automatic,force:options.force},policy,sourceRefs,prompt}))
  return {scope,options,sourceRefs,idempotencyKey,sourceRevision:Math.max(...sourceRefs.map(ref=>ref.revision)),prompt,signature,existing}
}
/** @param {Base & {scope:Scope,options:Options}} input */
export function previewKanataP7SqliteMemory(input){return pinned(input,(tx,operation)=>actualPlan(tx,operation,input.scope,input.options,input.tools))}
/** @param {Base & {scope:Scope,options:Options}} input */
export async function beginKanataP7SqliteMemory(input){
  return pinned(input,async(tx,operation)=>{
    const plan=await actualPlan(tx,operation,input.scope,input.options,input.tools)
    if(!plan)return null
    const {worldId,conversationId,instanceId}=plan.scope,now=input.tools.clock()
    need(safe(now)&&now<=MAX-120000)
    const domains=createKanataSqliteDomains(operation,input.tools)
    let taskId
    if(plan.existing){
      const old=plan.existing
      need(validId(old.id)&&(old.state==='pending'||old.state==='failed'||old.state==='running'&&Number(old.lease_until)<=now))
      taskId=String(old.id)
      need((await tx.query(pendingSql,[worldId,conversationId,taskId,Number(old.not_before)])).length===0)
    }else{
      taskId=input.tools.id()
      const task=await domains.autonomy.enqueue({id:taskId,worldId,conversationId,instanceId,kind:'memory',state:'pending',attempt:0,
        leaseUntil:0,sourceRefs:plan.sourceRefs,idempotencyKey:plan.idempotencyKey,sourceRevision:plan.sourceRevision,notBefore:now,resultEventIds:[]})
      need(task.id===taskId)
    }
    const task=await domains.autonomy.claim(worldId,taskId,now,now+120000)
    need(task.kind==='memory'&&task.state==='running'&&task.conversationId===conversationId&&task.instanceId===instanceId&&task.sourceCount===plan.sourceRefs.length)
    await proveTaskSources(domains,worldId,taskId,plan.sourceRefs)
    return {pin:{worldId,conversationId,instanceId,taskId,attempt:task.attempt,leaseUntil:task.leaseUntil},signature:plan.signature,options:plan.options,prompt:plan.prompt}
  })
}
/** @typedef {NonNullable<Awaited<ReturnType<typeof beginKanataP7SqliteMemory>>>} Prepared */
/** @param {Tx} tx @param {Operation} operation @param {Base} base @param {Prepared} prepared */
async function verify(tx,operation,base,prepared){
  const {pin,options,signature,prompt}=prepared
  const current=await actualPlan(tx,operation,{worldId:pin.worldId,conversationId:pin.conversationId,instanceId:pin.instanceId},options,base.tools)
  if(!current)throw refused()
  need(current.signature===signature&&JSON.stringify(current.prompt)===JSON.stringify(prompt)&&base.tools.clock()<pin.leaseUntil)
  const domains=createKanataSqliteDomains(operation,base.tools),header=await domains.autonomy.taskHeader(pin.worldId,pin.taskId)
  need(header?.kind==='memory'&&header.state==='running'&&header.attempt===pin.attempt&&header.leaseUntil===pin.leaseUntil
    &&header.conversationId===pin.conversationId&&header.instanceId===pin.instanceId&&current?.existing?.id===pin.taskId
    &&header.sourceCount===current.sourceRefs.length)
  await proveTaskSources(domains,pin.worldId,pin.taskId,current.sourceRefs)
  return {domains,header:/** @type {NonNullable<typeof header>} */(header),plan:current}
}
/** @param {Base} base @param {Prepared} prepared @param {Attempt} usage */
export function recordKanataP7SqliteMemoryAttempt(base,prepared,usage){
  const {pin}=prepared
  return pinned(base,async(tx,operation)=>{
    const domains=createKanataSqliteDomains(operation,base.tools)
    if(usage.status==='pending'){
      const {header}=await verify(tx,operation,base,prepared)
      need((await tx.query(pendingSql,[pin.worldId,pin.conversationId,pin.taskId,header.notBefore])).length===0
        &&(await tx.query(usageQueries[0],[pin.worldId,usage.id])).length===0)
    }else await usageProof(tx,pin,usage.id,'pending','memory')
    await domains.usage.record({...usage,worldId:pin.worldId,conversationId:pin.conversationId,instanceId:pin.instanceId,turnId:pin.taskId,purpose:'memory'})
    await usageProof(tx,pin,usage.id,usage.status,'memory')
    return {taskId:pin.taskId,attemptId:usage.id,status:usage.status}
  })
}
/** @param {Base} base @param {Prepared} prepared @param {string} errorCode */
export function failKanataP7SqliteMemory(base,prepared,errorCode='MEMORY_GENERATION_FAILED'){
  const {pin}=prepared
  return pinned(base,async(tx,operation)=>{
    const domains=createKanataSqliteDomains(operation,base.tools),header=await domains.autonomy.taskHeader(pin.worldId,pin.taskId)
    need(header?.kind==='memory'&&header.attempt===pin.attempt&&header.conversationId===pin.conversationId&&header.instanceId===pin.instanceId
      &&header.resultMemoryCount===0&&header.resultEventCount===0)
    if(!header)throw refused()
    need((await tx.query(pendingSql,[pin.worldId,pin.conversationId,pin.taskId,header.notBefore])).length===0)
    if(header.state==='cancelled'&&header.leaseUntil===0&&header.errorCode==='SOURCE_REVISED')return {taskId:pin.taskId,status:'cancelled'}
    need(header.state==='running'&&header.leaseUntil===pin.leaseUntil)
    await domains.autonomy.failTask(pin.worldId,pin.taskId,{attempt:pin.attempt,leaseUntil:pin.leaseUntil},errorCode)
    return {taskId:pin.taskId,status:'failed'}
  })
}
/** Independent exact source/result readback, including empty candidate sets.
 * @param {Base & {scope:Scope,taskId:string}} input */
export function readKanataP7SqliteMemoryOutcome(input){
  validate(input.scope,{automatic:false,force:false});need(validId(input.taskId))
  return pinned(input,async(tx,operation)=>{
    const {worldId,conversationId,instanceId}=input.scope,domains=createKanataSqliteDomains(operation,input.tools)
    const owners=await tx.query(sqliteSummaryQueries.OWNER),world=await domains.worlds.get(worldId)
    need(owners.length===1&&world?.identity.userId===owners[0].user_id&&!world.world.archived)
    const header=await domains.autonomy.taskHeader(worldId,input.taskId)
    need(header?.kind==='memory'&&header.state==='succeeded'&&header.conversationId===conversationId&&header.instanceId===instanceId
      &&header.resultMemoryCount<=10&&header.resultEventCount===0&&header.sourceCount>0&&header.sourceCount<=32)
    const sources=await domains.autonomy.taskSources(worldId,input.taskId)
    need(!sources.cursor&&sources.entries.length===header?.sourceCount)
    const access=await conversationAccess(tx,worldId,conversationId,instanceId);if(!access)throw refused()
    for(const ref of sources.entries){need(await sourceConversation(tx,worldId,ref)===conversationId);await requireSourceGrants(tx,ref,{worldId,instanceId,group:access.group,remember:true})}
    const results=await domains.autonomy.taskResults(worldId,input.taskId,'memories')
    need(!results.cursor&&results.ids.length===header?.resultMemoryCount)
    for(const id of results.ids){
      const detail=await domains.memories.managedDetailFor(input.scope,id)
      need(detail.canManage&&detail.layer==='L3'&&['candidate','active'].includes(detail.status))
      for(const ref of sources.entries)need((await tx.query(memorySourceSql,[worldId,id,ref.messageId,ref.revision])).length===1)
    }
    return {status:/** @type {const} */('succeeded'),taskId:input.taskId,memoryCount:results.ids.length}
  })
}
/** @param {Base} base @param {Prepared} prepared @param {string} [pendingAttemptId] */
export function verifyKanataP7SqliteMemoryDispatch(base,prepared,pendingAttemptId){
  return pinned(base,async(tx,operation)=>{
    await verify(tx,operation,base,prepared)
    if(pendingAttemptId!==undefined)await usageProof(tx,prepared.pin,pendingAttemptId,'pending','memory')
    return {taskId:prepared.pin.taskId,signature:prepared.signature}
  })
}
/** @param {Base} base @param {Prepared} prepared @param {string} attemptId @param {string} response */
export function finishKanataP7SqliteMemory(base,prepared,attemptId,response){
  const {pin}=prepared
  return pinned(base,async(tx,operation)=>{
    const {header,domains,plan}=await verify(tx,operation,base,prepared)
    need((await tx.query(pendingSql,[pin.worldId,pin.conversationId,pin.taskId,header.notBefore])).length===0)
    await usageProof(tx,pin,attemptId,'succeeded','memory')
    /** @type {import('../features/chat/domain/kanataTypes').Memory[]} */
    const drafts=[]
    const unique=new Set()
    try{
      for(const item of parseKanataMemoryTaskResponse('memory',pin.conversationId,response)){
        if(!item||typeof item.key!=='string'||!item.key.trim()||item.key.length>200||typeof item.content!=='string'||!item.content.trim()||item.content.length>4000)
          throw Object.assign(Error('INVALID_MEMORY_RESPONSE'),{code:'INVALID_MEMORY_RESPONSE'})
        const key=JSON.stringify([item.key,item.content].map(text=>text.normalize('NFKC').trim().replace(/\s+/g,' ').toLowerCase()))
        if(unique.has(key))continue;unique.add(key)
        drafts.push({id:base.tools.id(),worldId:pin.worldId,ownerType:'character',ownerId:pin.instanceId,
          layer:'L3',key:item.key,content:item.content,sourceRefs:plan.sourceRefs,status:'candidate',revision:1,visibility:'private',
          knownBy:[pin.instanceId],conversationId:pin.conversationId,generationKey:plan.idempotencyKey,
          confidence:['statement','inference','joke'].includes(item.confidence)?item.confidence:'inference'})
      }
    }catch(error){
      const code=error&&typeof error==='object'&&'code' in error?error.code:null
      if(code!=='INVALID_MEMORY_RESPONSE'&&code!=='MEMORY_RESPONSE_TOO_LARGE')throw error
      const failed=await domains.autonomy.finish(pin.worldId,pin.taskId,{attempt:pin.attempt,leaseUntil:pin.leaseUntil},{status:'failed',errorCode:code})
      need(failed.state==='failed'&&failed.resultMemoryCount===0&&failed.resultEventCount===0)
      return {taskId:pin.taskId,attempt:pin.attempt,state:'failed',errorCode:code}
    }
    const saved=await domains.autonomy.finish(pin.worldId,pin.taskId,{attempt:pin.attempt,leaseUntil:pin.leaseUntil},{status:'succeeded',events:[],memories:drafts})
    need(saved.state==='succeeded'&&saved.leaseUntil===0&&saved.resultEventCount===0&&saved.resultMemoryCount<=drafts.length)
    return {taskId:pin.taskId,attempt:pin.attempt,state:'succeeded',errorCode:null}
  })
}
/** @param {Base & {scope:Scope,options:Options,signal:AbortSignal,completion:typeof import('./aiClient.js').completeChat}} input */
export async function executeKanataP7SqliteMemory(input){
  const assertLive=()=>{input.assertOwner();need(!input.signal.aborted)}
  assertLive()
  const prepared=await beginKanataP7SqliteMemory(input);if(!prepared)return {status:/** @type {const} */('not-needed')}
  const {pin}=prepared
  /** @type {string|null} */ let pendingId=null
  /** @type {string|null} */ let succeededId=null
  try{
    const response=await input.completion({messages:prepared.prompt,stream:false,maxTokens:2048,signal:input.signal,
      async beforeTransport(){
        assertLive();if(!pendingId)throw refused();const id=pendingId
        await verifyKanataP7SqliteMemoryDispatch(input,prepared,id)
        assertLive()
      },
      async onAttempt(usage){
        input.assertOwner()
        if(usage.status==='pending'){assertLive();need(!pendingId&&!succeededId&&validId(usage.id))}
        else need(pendingId===usage.id&&(usage.status==='succeeded'||usage.status==='failed'))
        await recordKanataP7SqliteMemoryAttempt(input,prepared,usage)
        if(usage.status==='pending')pendingId=usage.id
        else{pendingId=null;if(usage.status==='succeeded')succeededId=usage.id}
      }})
    assertLive();need(validId(response.attemptId)&&response.attemptId===succeededId&&!pendingId)
    const saved=await finishKanataP7SqliteMemory({...input,assertOwner:assertLive},prepared,/** @type {string} */(response.attemptId),response.content)
    if(saved.state==='failed')throw Object.assign(Error(saved.errorCode??'MEMORY_GENERATION_FAILED'),{code:saved.errorCode})
    try{
      const proof=await readKanataP7SqliteMemoryOutcome({...input,taskId:pin.taskId})
      assertLive();return proof
    }catch{
      assertLive();return {status:/** @type {const} */('unconfirmed'),taskId:pin.taskId}
    }
  }catch(error){
    const raw=error&&typeof error==='object'&&'code' in error?error.code:null
    const code=raw==='INVALID_MEMORY_RESPONSE'||raw==='MEMORY_RESPONSE_TOO_LARGE'?raw:'MEMORY_GENERATION_FAILED'
    await failKanataP7SqliteMemory(input,prepared,code).catch(()=>{})
    throw error
  }
}
