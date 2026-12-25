// @ts-check
// Disposable signed activity projection proof. The actual SQLite repositories,
// not a second event model, create the deterministic events and social task.
import { createKanataEventRepository } from '../features/chat/storage/sqlite/kanataEventRepository.js'
import { createKanataWorldRepository } from '../features/chat/storage/sqlite/kanataWorldRepository.js'
import { createKanataAutonomyRepository } from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import { createKanataMessageRepository } from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataUsageRepository } from '../features/chat/storage/sqlite/kanataUsageRepository.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'

/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{publicId:string,memberId:string,hiddenId:string,sceneId:string,messageId:string,conversationId:string}} Proof */
/** @typedef {{stage:'seed'|'read'|'delete'|'deleted-read',worldId:string,otherWorldId:string,actors:string[],channel:'private'|'group',groupId:string,proof?:Proof}} Request */
/** @param {unknown} condition */
function need(condition){if(!condition)throw Error('P7_ACTIVITY_FIXTURE_REFUSED')}
const BASE_LOCATION='P7 世界动态专项地点'
const BASE_PUBLIC='P7 合成公开动态'
const BASE_MEMBER='P7 合成用户参与动态'
const BASE_HIDDEN='P7 合成角色私密动态'
const BASE_CONTENT_A='P7 合成角色交流第一段'
const BASE_CONTENT_B='P7 合成角色交流第二段'
const W=1800000
/** @param {()=>Promise<unknown>} action @param {RegExp} pattern */
async function refuse(action,pattern){
  try{await action()}catch(e){if(pattern.test(String(/** @type {Error} */ (e).message)))return;throw e}
  throw Error('P7_ACTIVITY_REFUSAL_REQUIRED')
}
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function runKanataP7NativeActivityFixture({request,operation,assertOwner,tools}){
  assertOwner()
  const {stage,worldId,otherWorldId,actors,channel,groupId}=request
  need((channel==='private'||channel==='group')&&validId(groupId))
  const group=channel==='group', suffix=group?'（群聊）':''
  const LOCATION=BASE_LOCATION+suffix,PUBLIC=BASE_PUBLIC+suffix,MEMBER=BASE_MEMBER+suffix,HIDDEN=BASE_HIDDEN+suffix
  const CONTENT_A=BASE_CONTENT_A+suffix,CONTENT_B=BASE_CONTENT_B+suffix
  need(['seed','read','delete','deleted-read'].includes(stage)&&validId(worldId)&&validId(otherWorldId)&&worldId!==otherWorldId
    &&Array.isArray(actors)&&actors.length===2&&actors.every(validId)&&actors[0]!==actors[1])
  return operation.transaction(async tx=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={
      async query(sql,args){assertOwner();const rows=await tx.query(sql,args);assertOwner();return rows},
      async execute(sql,args){assertOwner();const result=await tx.execute(sql,args);assertOwner();return result},
    }
    /** @type {Operation} */
    const op={transaction:async action=>{assertOwner();const result=await action(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_ACTIVITY_HEALTH_REFUSED')}}
    const worlds=createKanataWorldRepository(op),world=await worlds.get(worldId),other=await worlds.get(otherWorldId)
    if(!world||!other||world.world.archived||other.world.archived||world.identity.userId!==other.identity.userId)throw Error('P7_ACTIVITY_FIXTURE_REFUSED')
    const autonomy=createKanataAutonomyRepository(op,tools)
    const actorPage=await autonomy.actorFlagsPage(worldId)
    need(!actorPage.cursor&&actors.every(id=>actorPage.entries.some(a=>a.id===id)))
    const events=createKanataEventRepository(op,tools)
    /** @type {Proof} */
    let proof
    if(stage==='seed'){
      need(!request.proof)
      let cfg=await autonomy.readConfig(worldId)
      const anchor=Math.ceil(cfg.world.lastSimulatedAt/W)*W, now=anchor+8*W
      need(Number.isSafeInteger(now)&&now>anchor)
      await autonomy.configure(worldId,cfg.world.revision,{
        policy:{...cfg.policy,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'strict',socialChannel:channel},
        instanceFlags:actorPage.entries.map(row=>({id:row.id,autonomyEnabled:actors.includes(row.id),proactiveEnabled:false})),
        schedules:actors.map(id=>({id:tools.id(),worldId,instanceId:id,days:[1,2,3,4,5,6,7],startMinute:0,endMinute:1440,
          location:LOCATION,activity:'合成交流',resting:false,revision:1})),
      },anchor)
      cfg=await autonomy.readConfig(worldId)
      await autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},anchor)
      for(let window=0;window<9;window++){
        const plan=await autonomy.plan(worldId,now)
        if(!plan)break
        need(window<8)
        await autonomy.completeWindow(plan,now)
      }
      const plan=await autonomy.planSocial(worldId,now)
      if(!plan||!actors.every(id=>plan.social.participantIds.includes(id))||(group?plan.conversationId!==groupId:!!plan.conversationId))throw Error('P7_ACTIVITY_FIXTURE_REFUSED')
      const active=await autonomy.beginSocial(plan,now)
      const social=await autonomy.completeSocial(worldId,active.task.id,active.lease,
        plan.social.participantIds.map((speakerId,n)=>({speakerId,content:n===0?CONTENT_A:CONTENT_B,lifeSources:[]})),now)
      if(!active.task.conversationId)throw Error('P7_ACTIVITY_FIXTURE_REFUSED')
      let message
      if(group){
        const related=await events.userActivityGroup(worldId,'god',social.eventId)
        need(related.conversationId===groupId&&active.task.conversationId===groupId)
        const page=await createKanataMessageRepository(op,tools).recent({worldId,conversationId:groupId},10)
        const batch=page.messages.filter(m=>m.turnId===active.task.id&&m.batchId===active.task.id)
        need(batch.length===2&&batch.some(m=>m.content===CONTENT_B))
        message=batch.find(m=>m.content===CONTENT_A)
      }else{
        const scene=await events.userActivityPrivateScene(worldId,'god',social.eventId)
        message=scene.entries.find(row=>row.content===CONTENT_A)
      }
      if(!message)throw Error('P7_ACTIVITY_FIXTURE_REFUSED')
      /** @param {string} summary @param {'public'|'private'} visibility @param {string[]} participantIds */
      const put=async(summary,visibility,participantIds)=>{
        const result=await events.proposeAcknowledged({worldId,summary,visibility,participantIds,sourceRefs:[],causedByEventIds:[],
          kind:'note',effectiveAt:now},tools.id())
        await events.commitAcknowledged(worldId,result.id,1)
        return result.id
      }
      proof={publicId:await put(PUBLIC,'public',[actors[0]]),memberId:await put(MEMBER,'private',[world.identity.id,actors[0]]),
        hiddenId:await put(HIDDEN,'private',[actors[0]]),sceneId:social.eventId,messageId:message.id,conversationId:active.task.conversationId}
    }else{
      if(!request.proof||Object.keys(request.proof).sort().join(',')!=='conversationId,hiddenId,memberId,messageId,publicId,sceneId'
        ||!Object.values(request.proof).every(validId))throw Error('P7_ACTIVITY_FIXTURE_REFUSED')
      proof=request.proof
    }
    const normal=await events.userActivityPage(worldId,'ordinary')
    const god=await events.userActivityPage(worldId,'god')
    need(normal.entries.some(row=>row.id===proof.publicId&&row.summary===PUBLIC)
      &&normal.entries.some(row=>row.id===proof.memberId&&row.summary===MEMBER)
      &&!normal.entries.some(row=>row.id===proof.hiddenId||row.id===proof.sceneId||row.privateScene||row.groupScene))
    need(god.entries.some(row=>row.id===proof.hiddenId&&row.summary===HIDDEN))
    const foreign=await events.userActivityPage(otherWorldId,'god')
    need(!foreign.entries.some(row=>[proof.publicId,proof.memberId,proof.hiddenId,proof.sceneId].includes(row.id)))
    need(group?proof.conversationId===groupId:proof.conversationId!==groupId)
    await refuse(()=>events.userActivityGroup(worldId,'ordinary',proof.sceneId),/EVENT_ACTIVITY_GROUP_DENIED/)
    await refuse(()=>events.userActivityGroup(otherWorldId,'god',proof.sceneId),/EVENT_ACTIVITY_GROUP_DENIED/)
    await refuse(()=>events.userActivityGroup(worldId,'god',groupId),/EVENT_ACTIVITY_GROUP_DENIED/)
    await refuse(()=>events.userActivityPrivateScene(worldId,'ordinary',proof.sceneId),/EVENT_ACTIVITY_SCENE_DENIED/)
    await refuse(()=>events.userActivityPrivateScene(otherWorldId,'god',proof.sceneId),/EVENT_ACTIVITY_SCENE_DENIED/)
    await refuse(()=>events.userActivityPrivateScene(worldId,'god',proof.hiddenId),/EVENT_ACTIVITY_SCENE_DENIED/)
    const context=await events.context(worldId,{instanceId:actors[1],group:false},[])
    need(!context.events.some(row=>row.id===proof.hiddenId))
    if(group){
      await refuse(()=>events.userActivityPrivateScene(worldId,'god',proof.sceneId),/EVENT_ACTIVITY_SCENE_DENIED/)
      if(stage!=='deleted-read'){
        const related=await events.userActivityGroup(worldId,'god',proof.sceneId)
        need(related.worldId===worldId&&related.conversationId===groupId&&related.eventId===proof.sceneId
          &&god.entries.some(r=>r.id===proof.sceneId&&r.groupScene&&!r.privateScene))
        if(stage==='delete'){
          await createKanataMessageRepository(op,tools).revise({worldId,conversationId:groupId},proof.messageId,1,{content:'',deleted:true})
          await refuse(()=>events.userActivityGroup(worldId,'god',proof.sceneId),/EVENT_ACTIVITY_GROUP_(DENIED|UNAVAILABLE)/)
        }
      }else await refuse(()=>events.userActivityGroup(worldId,'god',proof.sceneId),/EVENT_ACTIVITY_GROUP_(DENIED|UNAVAILABLE)/)
    }else if(stage==='seed'||stage==='read'||stage==='delete'){
      await refuse(()=>events.userActivityGroup(worldId,'god',proof.sceneId),/EVENT_ACTIVITY_GROUP_DENIED/)
      const scene=await events.userActivityPrivateScene(worldId,'god',proof.sceneId)
      need(scene.entries.length===2&&scene.entries.some(row=>row.id===proof.messageId&&row.content===CONTENT_A)
        &&scene.entries.some(row=>row.content===CONTENT_B)&&god.entries.some(row=>row.id===proof.sceneId&&row.privateScene))
      if(stage==='delete'){
        await createKanataMessageRepository(op,tools).revise({worldId,conversationId:proof.conversationId},proof.messageId,1,{content:'',deleted:true})
        await refuse(()=>events.userActivityPrivateScene(worldId,'god',proof.sceneId),/EVENT_ACTIVITY_SCENE_(DENIED|UNAVAILABLE)/)
      }
    }else await refuse(()=>events.userActivityPrivateScene(worldId,'god',proof.sceneId),/EVENT_ACTIVITY_SCENE_(DENIED|UNAVAILABLE)/)
    const usage=await createKanataUsageRepository(op).aggregateRecorded()
    assertOwner()
    return Object.freeze({usage,proof,stage,channel,ordinaryHidden:true,godExplicit:true,foreignDenied:true,actorDenied:true,
      deleted:stage==='delete'||stage==='deleted-read'})
  })
}
