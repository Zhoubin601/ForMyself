// @ts-check
// Actual native-owned proactive contact stages. The existing foreground
// contact context, policy, lease, usage and atomic result are reused.
// No configuration mutation, fabricated clock, provider or platform dispatch.
import {createKanataSqliteDomains} from '../features/chat/storage/sqlite/kanataSqliteDomains.js'
import {createKanataMessageRepository} from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import {createKanataConversationRepository} from '../features/chat/storage/sqlite/kanataConversationRepository.js'
import {createKanataDeferredReplyRepository} from '../features/chat/storage/sqlite/kanataDeferredReplyRepository.js'
import {kanataQuietTime} from '../features/chat/autonomy/kanataContact.js'
import {readKanataSqliteContactContext,contactContextSignature} from './kanataSqliteContactContext.js'
import {pinned,usageProof} from './kanataP7SqliteSummaryPlan.js'
import {attemptShape} from './kanataP7NativeSummaryStage.js'
import {usageQueries} from '../features/chat/storage/sqlite/kanataUsageRepository.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
/** @typedef {import('../platform/ai/completionTypes').CompletionAttempt} Attempt */
/** @typedef {{worldId:string,conversationId:string,instanceId:string,taskId:string,attempt:number,leaseUntil:number}} Pin */
/** @typedef {{ownerId:string,worldId:string,conversationId:string,instanceId:string,taskId:string,checkAt:number}} Waiting */
/** @typedef {{ownerId:string,prepared:{pin:Pin,options:{automatic:true,force:false},signature:string,prompt:import('../platform/ai/completionTypes').CompletionOptions['messages']}}} State */
/** @typedef {{stage:'plan',worldId:string}|{stage:'begin',waiting:Waiting}|
 * {stage:'prepare'|'fail'|'outcome',state:State}|{stage:'pending'|'settle',state:State,attempt:Attempt,dispatchReceipt?:string}|
 * {stage:'dispatch',state:State,attemptId:string}|{stage:'complete',state:State,attemptId:string,response:string}|
 * {stage:'notifyClaim',state:State,messageId:string}|{stage:'notifySettle',state:State,messageId:string,outcome:'sent'|'denied'|'failed'}} Request */
const refused=()=>Object.assign(Error('P7_NATIVE_ACTUAL_CONTACT_REFUSED'),{code:'P7_NATIVE_ACTUAL_CONTACT_REFUSED'})
/** @param {unknown} ok */
function need(ok){if(!ok)throw refused()}
/** @param {unknown} value */
const safe=value=>typeof value==='number'&&Number.isSafeInteger(value)&&value>=0
const ownerSql='SELECT user_id FROM dataset_metadata WHERE singleton=1'
const outstandingSql="SELECT id FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND started_at>=? AND purpose='proactive' AND status IN ('pending','succeeded') LIMIT 1"
const pendingSql="SELECT id FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND started_at>=? AND purpose='proactive' AND status='pending' LIMIT 1"
const outcomeSql=`SELECT id,revision,substr(content,1,4001) AS content FROM messages WHERE world_id=? AND conversation_id=? AND sender_id=?
  AND turn_id=? AND batch_id=? AND role='assistant' AND status='complete' AND coalesce(deleted,0)=0 LIMIT 2`
const contactMetaSql=`SELECT json_extract(metadata_json,'$.contact.notificationId') AS notification_id,
  json_extract(metadata_json,'$.contact.notificationState') AS notification_state FROM background_tasks WHERE world_id=? AND id=?`
const anyContactMessageSql="SELECT 1 FROM messages WHERE world_id=? AND conversation_id=? AND turn_id=? LIMIT 1"
export const nativeActualContactQueries={OWNER:ownerSql,OUTSTANDING:outstandingSql,PENDING:pendingSql,OUTCOME:outcomeSql,CONTACT_META:contactMetaSql,ANY_MESSAGE:anyContactMessageSql}

/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string}} input */
export async function runKanataP7NativeActualContact({request,operation,assertOwner,now,id}){
  assertOwner();need(request&&safe(now))
  return pinned({operation,assertOwner,tools:{id,clock:()=>now}},async(tx,scoped)=>{
    const tools={id,clock:()=>now},domains=createKanataSqliteDomains(scoped,tools)
    const owners=await tx.query(ownerSql),ownerId=String(owners[0]?.user_id??'')
    need(owners.length===1&&validId(ownerId))
    const candidate={
      /** @type {ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>['withDomains']} */
      withDomains:async(opts,work)=>{opts.assertOwner?.();const result=await work(domains);opts.assertOwner?.();return result},
      /** @type {ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>['withRepositories']} */
      withRepositories:async(opts,work)=>{
        opts.assertOwner?.()
        const result=await work(createKanataMessageRepository(scoped,tools),createKanataConversationRepository(scoped),createKanataDeferredReplyRepository(scoped),domains)
        opts.assertOwner?.();return result
      },
    }
    /** @param {string} worldId @param {boolean} [bookkeeping] */
    const requireWorld=async (worldId,bookkeeping=false)=>{
      need(validId(worldId))
      const record=await domains.worlds.get(worldId)
      need(record?.identity.userId===ownerId&&(bookkeeping||!record.world.archived))
    }
    if(request.stage==='plan'){
      need(Object.keys(request).sort().join(',')==='stage,worldId')
      await requireWorld(request.worldId)
      const plan=await domains.autonomy.planContact(request.worldId,now)
      if(!plan)return {stage:'plan',status:'not-needed',worldId:request.worldId}
      need(plan.kind==='proactive'&&plan.state==='pending'&&plan.hasContact&&validId(plan.id)&&validId(plan.conversationId)&&validId(plan.instanceId)&&safe(plan.notBefore))
      return {stage:'plan',status:'waiting',waiting:{ownerId,worldId:request.worldId,conversationId:plan.conversationId,instanceId:plan.instanceId,taskId:plan.id,checkAt:plan.notBefore}}
    }
    if(request.stage==='begin'){
      need(Object.keys(request).sort().join(',')==='stage,waiting')
      const w=request.waiting
      need(w&&Object.keys(w).sort().join(',')==='checkAt,conversationId,instanceId,ownerId,taskId,worldId'&&w.ownerId===ownerId
        &&[w.worldId,w.conversationId,w.instanceId,w.taskId].every(validId)&&safe(w.checkAt))
      await requireWorld(w.worldId)
      if(now<w.checkAt)return {stage:'begin',status:'not-ready'}
      const plan=await domains.autonomy.planContact(w.worldId,now)
      if(!plan)return {stage:'begin',status:'not-ready'}
      need(plan.id===w.taskId&&plan.instanceId===w.instanceId&&plan.conversationId===w.conversationId&&plan.notBefore===w.checkAt)
      const begun=await domains.autonomy.beginContact(w.worldId,plan.id,now)
      const pin={worldId:w.worldId,conversationId:w.conversationId,instanceId:w.instanceId,taskId:w.taskId,attempt:begun.lease.attempt,leaseUntil:begun.lease.leaseUntil}
      const context=await readKanataSqliteContactContext({candidate,assertActive:assertOwner,worldId:w.worldId,task:begun.task,lease:begun.lease,clock:()=>now})
      need(new TextEncoder().encode(context.built.messages.map(m=>m.content).join('\n')).length<=128000)
      return {stage:'begin',status:'ready',state:{ownerId,prepared:{pin,options:{automatic:true,force:false},signature:contactContextSignature(context),prompt:context.built.messages}}}
    }
    const shapes={prepare:'stage,state',fail:'stage,state',outcome:'stage,state',
      pending:'attempt,stage,state',settle:request.stage==='settle'&&request.dispatchReceipt!==undefined?'attempt,dispatchReceipt,stage,state':'attempt,stage,state',
      dispatch:'attemptId,stage,state',complete:'attemptId,response,stage,state',notifyClaim:'messageId,stage,state',notifySettle:'messageId,outcome,stage,state'}
    need(Object.keys(request).sort().join(',')===shapes[request.stage])
    const state=request.state,prepared=state?.prepared,pin=prepared?.pin
    need(state&&Object.keys(state).sort().join(',')==='ownerId,prepared'&&state.ownerId===ownerId
      &&prepared&&Object.keys(prepared).sort().join(',')==='options,pin,prompt,signature'
      &&pin&&Object.keys(pin).sort().join(',')==='attempt,conversationId,instanceId,leaseUntil,taskId,worldId'
      &&[pin.worldId,pin.conversationId,pin.instanceId,pin.taskId].every(validId)&&safe(pin.attempt)&&pin.attempt>=1&&safe(pin.leaseUntil)
      &&prepared.options.automatic===true&&prepared.options.force===false&&/^[a-f0-9]{64}$/.test(prepared.signature)&&Array.isArray(prepared.prompt))
    const {worldId,conversationId,instanceId,taskId,attempt,leaseUntil}=pin,lease={attempt,leaseUntil}
    await requireWorld(worldId,['settle','fail','notifySettle'].includes(request.stage))
    const task=await domains.autonomy.taskHeader(worldId,taskId)
    if(!task)throw refused()
    need(task.kind==='proactive'&&task.hasContact&&task.conversationId===conversationId&&task.instanceId===instanceId&&task.attempt===attempt)
    const verify=async()=>{
      need(task.state==='running'&&task.leaseUntil===leaseUntil&&now<leaseUntil)
      const context=await readKanataSqliteContactContext({candidate,assertActive:assertOwner,worldId,task,lease,clock:()=>now})
      need(contactContextSignature(context)===prepared.signature&&JSON.stringify(context.built.messages)===JSON.stringify(prepared.prompt))
      return context
    }
    /** @param {string} id */
    const receipt=id=>sha256Text(JSON.stringify(['proactive',ownerId,worldId,conversationId,instanceId,taskId,attempt,leaseUntil,prepared.signature,id]))
    const outcome=async()=>{
      need(task.state==='succeeded'&&task.leaseUntil===0&&task.resultMemoryCount===0&&task.resultEventCount===0)
      const rows=await tx.query(outcomeSql,[worldId,conversationId,instanceId,taskId,taskId]),message=rows[0]
      need(rows.length===1&&validId(message.id)&&message.revision===1&&typeof message.content==='string'&&message.content.trim()&&message.content.length<=4000)
      const meta=await tx.query(contactMetaSql,[worldId,taskId]),contact=meta[0]
      need(meta.length===1&&safe(contact.notification_id)&&Number(contact.notification_id)>0
        &&['none','dispatching','sent','denied','failed'].includes(String(contact.notification_state)))
      return {messageId:String(message.id),content:String(message.content),notificationId:Number(contact.notification_id),notificationState:String(contact.notification_state)}
    }
    if(request.stage==='prepare'){
      await verify()
      return {stage:'prepare',taskId,signature:prepared.signature,messages:prepared.prompt}
    }
    if(request.stage==='pending'||request.stage==='settle'){
      const usage=request.attempt;attemptShape(usage,need)
      if(request.stage==='pending'){
        need(usage.status==='pending')
        await verify()
        need((await tx.query(outstandingSql,[worldId,conversationId,taskId,task.notBefore])).length===0
          &&(await tx.query(usageQueries[0],[worldId,usage.id])).length===0)
      }else{
        need(usage.status==='failed'||usage.status==='succeeded'&&request.dispatchReceipt===receipt(usage.id))
        await usageProof(tx,pin,usage.id,'pending','proactive')
      }
      await domains.usage.record({...usage,worldId,conversationId,instanceId,turnId:taskId,purpose:'proactive'})
      await usageProof(tx,pin,usage.id,usage.status,'proactive')
      return {stage:request.stage,taskId,attemptId:usage.id,status:usage.status}
    }
    if(request.stage==='dispatch'){
      await verify();await usageProof(tx,pin,request.attemptId,'pending','proactive')
      return {stage:'dispatch',status:'ready',taskId,signature:prepared.signature,attemptId:request.attemptId,dispatchReceipt:receipt(request.attemptId)}
    }
    if(request.stage==='fail'){
      need((await tx.query(pendingSql,[worldId,conversationId,taskId,task.notBefore])).length===0
        &&(await tx.query(anyContactMessageSql,[worldId,conversationId,taskId])).length===0)
      if(task.state==='cancelled'&&task.leaseUntil===0)return {stage:'fail',taskId,status:'cancelled'}
      need(task.state==='running'&&task.leaseUntil===leaseUntil)
      await domains.autonomy.failTask(worldId,taskId,lease,'CONTACT_GENERATION_FAILED')
      return {stage:'fail',taskId,status:'failed'}
    }
    if(request.stage==='complete'){
      const context=await verify()
      need((await tx.query(pendingSql,[worldId,conversationId,taskId,task.notBefore])).length===0)
      await usageProof(tx,pin,request.attemptId,'succeeded','proactive')
      if(typeof request.response!=='string'||!request.response.trim()||request.response.length>4000){
        await domains.autonomy.failTask(worldId,taskId,lease,'INVALID_CONTACT_REPLY')
        return {stage:'complete',taskId,attempt,state:'failed',errorCode:'INVALID_CONTACT_REPLY'}
      }
      const result=await domains.autonomy.completeContact(worldId,taskId,lease,request.response,context.built.lifeSources,now,{
        memoryIds:context.promptInput.knowledge.memories.map(m=>m.id),messageIds:context.history.map(m=>m.id),
        eventIds:context.promptInput.verified.events.map(e=>e.id),
      })
      need(result.task.state==='succeeded'&&result.task.leaseUntil===0&&result.message.turnId===taskId)
      return {stage:'complete',taskId,attempt,state:'succeeded',errorCode:null}
    }
    if(request.stage==='outcome')return {stage:'outcome',status:'succeeded',taskId,...await outcome()}
    if(request.stage==='notifyClaim'){
      const proof=await outcome();need(proof.messageId===request.messageId&&proof.notificationState==='none')
      const config=await domains.autonomy.readConfig(worldId)
      if(!config.world.notificationsEnabled||kanataQuietTime({worlds:[config.world],autonomyPolicies:[config.policy]},worldId,now))
        return {stage:'notifyClaim',taskId,status:'not-needed'}
      await domains.autonomy.setContactNotificationState(worldId,taskId,'dispatching',now)
      const after=await outcome();need(after.notificationState==='dispatching'&&after.notificationId===proof.notificationId)
      return {stage:'notifyClaim',taskId,status:'dispatching',notificationId:proof.notificationId,messageId:proof.messageId}
    }
    if(request.stage==='notifySettle'){
      const proof=await outcome()
      need(proof.messageId===request.messageId&&proof.notificationState==='dispatching'&&['sent','denied','failed'].includes(request.outcome))
      await domains.autonomy.setContactNotificationState(worldId,taskId,request.outcome)
      const after=await outcome();need(after.notificationState===request.outcome)
      return {stage:'notifySettle',taskId,status:after.notificationState}
    }
    throw refused()
  })
}
