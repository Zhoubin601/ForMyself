// @ts-check
// Signed disposable contact lifecycle proof. The native caller owns a distinct
// pinned transaction for each phase. In particular, the platform is NOT
// called within generate or claim. No provider/network or release authority.
import {createKanataAutonomyRepository} from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import {createKanataMessageRepository} from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {'none'|'dispatching'|'sent'|'denied'|'failed'} State */
/** @typedef {{worldId:string,conversationId:string,instanceId:string,now:number,
 * phase:'generate'|'claim'|'settle'|'read',notificationsEnabled:boolean,
 * taskId:string|null,messageId:string|null,outcome:State}} Request */
const GREETING='P7 原生主动联系合成问候'
/** @param {unknown} condition */
function need(condition){if(!condition)throw Error('P7_CONTACT_FIXTURE_REFUSED')}

/** @param {{request:Request,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function runKanataP7NativeContactFixture({request,operation,assertOwner,tools}){
  assertOwner()
  need(request&&Object.keys(request).sort().join(',')==='conversationId,instanceId,messageId,notificationsEnabled,now,outcome,phase,taskId,worldId')
  const {worldId,conversationId,instanceId,now,phase,notificationsEnabled,outcome}=request
  let {taskId,messageId}=request
  need([worldId,conversationId,instanceId].every(validId)&&Number.isSafeInteger(now)&&now>=0
    &&Number.isSafeInteger(now+7200000)&&typeof notificationsEnabled==='boolean'
    &&['generate','claim','settle','read'].includes(phase)&&['none','dispatching','sent','denied','failed'].includes(outcome))
  need(phase==='generate'?taskId===null&&messageId===null&&outcome==='none':validId(taskId)&&validId(messageId))
  need(phase!=='claim'||outcome==='dispatching')
  need(phase!=='settle'||['sent','denied','failed'].includes(outcome))
  return operation.transaction(async tx=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={
      async query(sql,args){assertOwner();const rows=await tx.query(sql,args);assertOwner();return rows},
      async execute(sql,args){assertOwner();const result=await tx.execute(sql,args);assertOwner();return result},
    }
    /** @type {Operation} */
    const guardedOp={transaction:async work=>{assertOwner();const result=await work(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_CONTACT_HEALTH_UNAVAILABLE')}}
    const autonomy=createKanataAutonomyRepository(guardedOp,tools),messages=createKanataMessageRepository(guardedOp,tools)
    need(await autonomy.actorPrivateConversation(worldId,instanceId)===conversationId)
    if(phase==='generate'){
      const cfg=await autonomy.readConfig(worldId)
      const actors=await autonomy.actorFlagsPage(worldId),schedules=await autonomy.schedulesPage(worldId)
      need(!cfg.world.archived&&!actors.cursor&&!schedules.cursor&&actors.entries.some(a=>a.id===instanceId))
      // Disposable actor selection without changing another world or dropping
      // existing schedule rows; independent autonomy remains disabled.
      await autonomy.configure(worldId,cfg.world.revision,{
        policy:{...cfg.policy,quietStartMinute:0,quietEndMinute:0,dailyDialogueLimit:0},
        instanceFlags:actors.entries.map(a=>({id:a.id,autonomyEnabled:a.autonomyEnabled,proactiveEnabled:a.id===instanceId})),
        schedules:schedules.entries,
      },now)
      const fresh=await autonomy.readConfig(worldId)
      await autonomy.setActivity(worldId,fresh.world.revision,{autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled},now)
      const plan=await autonomy.planContact(worldId,now)
      if(!plan)throw Error('P7_CONTACT_FIXTURE_REFUSED')
      need(plan.kind==='proactive'&&plan.hasContact&&plan.state==='pending'&&plan.conversationId===conversationId
        &&plan.instanceId===instanceId&&plan.notBefore===now+120000)
      const begun=await autonomy.beginContact(worldId,plan.id,now+120000)
      const done=await autonomy.completeContact(worldId,plan.id,begun.lease,GREETING,[],now+120001)
      taskId=done.task.id;messageId=done.message.id
      need(await autonomy.planContact(worldId,now+120002)===null)
    }
    if(taskId===null||messageId===null)throw Error('P7_CONTACT_FIXTURE_REFUSED')
    const task=await autonomy.taskHeader(worldId,taskId)
    const msg=await messages.get({worldId,conversationId},messageId)
    need(task?.state==='succeeded'&&task.kind==='proactive'&&task.hasContact&&task.attempt===1&&task.leaseUntil===0
      &&task.conversationId===conversationId&&task.instanceId===instanceId
      &&msg?.role==='assistant'&&msg.senderId===instanceId&&msg.turnId===taskId&&msg.content===GREETING&&!msg.deleted)
    // The existing exact product task metadata statement, not a new generic
    // query surface. Native independently checks the persisted state and row.
    const readContact=async()=>{
      const [row]=await guarded.query('SELECT metadata_json FROM background_tasks WHERE world_id=? AND id=?',[worldId,taskId])
      const value=JSON.parse(String(row?.metadata_json)).contact
      need(value&&Number.isSafeInteger(value.notificationId)&&value.notificationId>=910000000&&value.notificationId<911000000)
      return value
    }
    const previous=await readContact()
    if(phase==='claim'){
      need(notificationsEnabled&&previous.notificationState==='none')
      await autonomy.setContactNotificationState(worldId,taskId,'dispatching',now)
    }else if(phase==='settle'){
      need(notificationsEnabled&&previous.notificationState==='dispatching')
      await autonomy.setContactNotificationState(worldId,taskId,
        /** @type {'sent'|'denied'|'failed'} */ (outcome))
    }
    const current=await readContact()
    need(current.notificationState===outcome&&current.notificationId===previous.notificationId)
    assertOwner()
    return Object.freeze({worldId,conversationId,instanceId,taskId,messageId,notificationId:Number(current.notificationId),
      outcome,phase,now,notificationsEnabled})
  })
}
