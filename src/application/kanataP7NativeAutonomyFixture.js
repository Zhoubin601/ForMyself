// @ts-check
// Signed synthetic rule-window rehearsal, never a production timer or provider.
// One pinned world and exactly two existing synthetic actors; all business
// operations reuse the SQLite autonomy repository instead of reimplementing it.
import { createKanataAutonomyRepository } from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import { KANATA_WINDOW_MS } from '../features/chat/autonomy/kanataAutonomy.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'

/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{worldId:string,actors:string[],phase:'start'|'resume',watermark:number}} Request */
/** @typedef {import('../features/chat/domain/kanataTypes').World} World */
/** @param {unknown} value */
function need(value){if(!value)throw Error('P7_AUTONOMY_FIXTURE_REFUSED')}
/** @param {World} world @param {boolean} auto @param {boolean} proactive @param {boolean} notifications */
function flags(world,auto,proactive,notifications){
  need(world.autonomyEnabled===auto&&world.proactiveEnabled===proactive&&world.notificationsEnabled===notifications)
}
const W=KANATA_WINDOW_MS
const LOCATION='P7规则验收地点'
/**
 * All logical clock values are relative to the durable watermark pinned by
 * native. This deterministic disposable fixture must never be used as wall time.
 * @param {{request:Request,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input
 */
export async function runKanataP7NativeAutonomyFixture({request,operation,assertOwner,tools}){
  assertOwner()
  need(request&&Object.keys(request).sort().join(',')==='actors,phase,watermark,worldId')
  const {worldId,actors,phase,watermark}=request
  need(validId(worldId)&&Array.isArray(actors)&&actors.length===2&&actors.every(validId)&&actors[0]!==actors[1]
    &&(phase==='start'||phase==='resume')&&Number.isSafeInteger(watermark)&&watermark>=0
    &&Number.isSafeInteger(watermark+30*W))
  return operation.transaction(async tx=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={
      async query(sql,args){assertOwner();const result=await tx.query(sql,args);assertOwner();return result},
      async execute(sql,args){assertOwner();const result=await tx.execute(sql,args);assertOwner();return result},
    }
    /** @type {Operation} */
    const guardedOp={transaction:async action=>{assertOwner();const result=await action(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_AUTONOMY_HEALTH_NOT_AVAILABLE')}}
    const autonomy=createKanataAutonomyRepository(guardedOp,tools)
    let cfg=await autonomy.readConfig(worldId)
    need(!cfg.world.archived&&cfg.world.lastSimulatedAt===watermark)
    const page=await autonomy.actorFlagsPage(worldId)
    need(!page.cursor&&actors.every(id=>page.entries.some(row=>row.id===id)))
    let windows=0,skippedMs=0,events=0
    const anchor=Math.ceil(watermark/W)*W
    let finish=anchor
    let firstStart=0
    if(phase==='start'){
      await autonomy.configure(worldId,cfg.world.revision,{
        policy:{...cfg.policy,dailyDialogueLimit:0,maxCatchUpHours:6,freedom:'strict'},
        instanceFlags:page.entries.map(row=>({id:row.id,autonomyEnabled:actors.includes(row.id),proactiveEnabled:false})),
        schedules:actors.map(id=>({id:tools.id(),worldId,instanceId:id,days:[1,2,3,4,5,6,7],startMinute:0,endMinute:1440,
          location:LOCATION,activity:'共享规则活动',resting:false,revision:1})),
      },anchor)
      cfg=await autonomy.readConfig(worldId)
      await autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:true},anchor)
      cfg=await autonomy.readConfig(worldId)
      flags(cfg.world,true,false,true);need(cfg.world.lastSimulatedAt===anchor&&cfg.policy.dailyDialogueLimit===0)
      // Only six recent windows, despite twelve hours of enabled-time backlog.
      finish=anchor+24*W
      for(let i=0;i<6;i++){
        const plan=await autonomy.plan(worldId,finish)
        if(!plan)throw Error('P7_AUTONOMY_FIXTURE_REFUSED')
        if(i===0){firstStart=plan.start;need(plan.from===anchor&&plan.start===finish-6*W&&plan.skippedMs===18*W)}
        else need(plan.start===finish-(6-i)*W&&plan.skippedMs===0)
        const task=await autonomy.completeWindow(plan,finish)
        need(task.state==='succeeded'&&task.kind==='world')
        const replay=await autonomy.completeWindow(plan,finish)
        need(replay.id===task.id)
        events+=task.resultEventCount;windows++;skippedMs+=plan.skippedMs
      }
      need(events>=2&&await autonomy.plan(worldId,finish)===null&&await autonomy.planSocial(worldId,finish)===null)
      cfg=await autonomy.readConfig(worldId)
      flags(cfg.world,true,false,true);need(cfg.world.lastSimulatedAt===finish)
      // Toggling unrelated flags must not move the watermark.
      await autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:true,notificationsEnabled:false},finish+W)
      cfg=await autonomy.readConfig(worldId)
      flags(cfg.world,true,true,false);need(cfg.world.lastSimulatedAt===finish)
      await autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:false},finish)
      cfg=await autonomy.readConfig(worldId);flags(cfg.world,false,true,false);need(cfg.world.lastSimulatedAt===finish)
    }else{
      flags(cfg.world,false,true,false);need(cfg.policy.dailyDialogueLimit===0&&anchor===watermark)
      const reopen=watermark+8*W
      need(await autonomy.plan(worldId,reopen)===null&&await autonomy.planSocial(worldId,reopen)===null)
      await autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:true},reopen)
      cfg=await autonomy.readConfig(worldId)
      flags(cfg.world,true,false,true);need(cfg.world.lastSimulatedAt===reopen&&await autonomy.plan(worldId,reopen)===null)
      finish=reopen+W
      const plan=await autonomy.plan(worldId,finish)
      if(!plan)throw Error('P7_AUTONOMY_FIXTURE_REFUSED')
      firstStart=plan.start
      need(plan.from===reopen&&plan.start===reopen&&plan.end===finish&&plan.skippedMs===0)
      const task=await autonomy.completeWindow(plan,finish)
      need(task.state==='succeeded'&&task.kind==='world')
      windows=1;events=task.resultEventCount
      need(await autonomy.planSocial(worldId,finish)===null&&await autonomy.plan(worldId,finish)===null)
      cfg=await autonomy.readConfig(worldId);flags(cfg.world,true,false,true);need(cfg.world.lastSimulatedAt===finish)
    }
    assertOwner()
    return Object.freeze({worldId,phase,watermark:finish,windows,skippedMs,events,firstStart,socialBlocked:true,
      autonomyEnabled:cfg.world.autonomyEnabled,proactiveEnabled:cfg.world.proactiveEnabled,notificationsEnabled:cfg.world.notificationsEnabled})
  })
}
