// @ts-check
// One deterministic simulation window on the current signed native worker.
// The renderer may confirm up to six separate windows, but never supplies time,
// SQL, model calls or event bodies. Each window is independently durable.
import {createKanataAutonomyRepository,readActivityControl} from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{worldId:string,worldRevision:number,watermark:number}} Request */
// Native independent receipt query, indexed by world/kind/idempotency key.
// Counts only the selected task's links, never the full archive.
export const manualWindowProof=`SELECT t.state,t.source_revision,t.attempt,t.not_before,t.lease_until,t.window_task_id,
  json_extract(t.metadata_json,'$.simulationWindow.start') AS start,
  json_extract(t.metadata_json,'$.simulationWindow.end') AS end,
  json_extract(t.metadata_json,'$.simulationWindow.skippedMs') AS skipped,
  json_extract(t.metadata_json,'$.simulationWindow.timeZone') AS zone,
  (SELECT count(*) FROM task_sources s WHERE s.world_id=t.world_id AND s.task_id=t.id) AS sources,
  (SELECT count(*) FROM task_result_memories s WHERE s.world_id=t.world_id AND s.task_id=t.id) AS memories,
  (SELECT count(*) FROM task_social_participants s WHERE s.world_id=t.world_id AND s.task_id=t.id) AS social,
  (SELECT count(*) FROM task_result_events e WHERE e.world_id=t.world_id AND e.task_id=t.id) AS events,
  (SELECT count(*) FROM task_result_events r JOIN world_events e ON e.world_id=r.world_id AND e.id=r.event_id
    WHERE r.world_id=t.world_id AND r.task_id=t.id AND e.status='committed' AND e.kind IN ('move','rest')
      AND e.visibility='private' AND e.causality='explicit' AND e.effective_at=json_extract(t.metadata_json,'$.simulationWindow.end')) AS verified
  FROM background_tasks t WHERE t.world_id=? AND t.kind='world' AND t.idempotency_key=?`
const refused=()=>Error('P7_MANUAL_WINDOW_REFUSED')
/** @param {unknown} n */
const safe=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=0
/** @param {unknown} ok */
function need(ok){if(!ok)throw refused()}
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string}} input */
export async function runKanataP7NativeManualWindow({request,operation,assertOwner,now,id}){
  assertOwner()
  need(request&&Object.keys(request).sort().join(',')==='watermark,worldId,worldRevision'&&validId(request.worldId)
    &&safe(request.worldRevision)&&request.worldRevision>=1&&safe(request.watermark)&&safe(now))
  return operation.transaction(async raw=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const tx={async query(sql,args){assertOwner();const v=await raw.query(sql,args);assertOwner();return v},
      async execute(sql,args){assertOwner();const v=await raw.execute(sql,args);assertOwner();return v}}
    /** @type {Operation} */
    const scoped={transaction:async fn=>{assertOwner();const result=await fn(tx);assertOwner();return result},health:()=>{throw refused()}}
    const repo=createKanataAutonomyRepository(scoped,{id,clock:()=>now})
    const before=(await readActivityControl(tx,request.worldId)).world
    need(before.worldRevision===request.worldRevision&&before.lastSimulatedAt===request.watermark&&before.autonomyEnabled)
    const plan=await repo.plan(request.worldId,now)
    if(!plan){
      assertOwner();return {worldId:request.worldId,worldRevision:request.worldRevision,from:request.watermark,watermark:request.watermark,
        windows:0,events:0,skippedMs:0,more:false}
    }
    need(plan.worldRevision===request.worldRevision&&plan.from===request.watermark&&safe(plan.skippedMs)
      &&safe(plan.start)&&safe(plan.end)&&plan.end>plan.start&&plan.end-plan.start<=1800000&&plan.start>=plan.from&&plan.start-plan.from===plan.skippedMs)
    const task=await repo.completeWindow(plan,now)
    need(task.kind==='world'&&task.state==='succeeded'&&safe(task.resultEventCount))
    const after=(await readActivityControl(tx,request.worldId)).world
    need(after.worldRevision===request.worldRevision&&after.lastSimulatedAt===plan.end&&after.autonomyEnabled===before.autonomyEnabled
      &&after.proactiveEnabled===before.proactiveEnabled&&after.notificationsEnabled===before.notificationsEnabled)
    const more=Boolean(await repo.plan(request.worldId,now));assertOwner()
    return {worldId:request.worldId,worldRevision:request.worldRevision,from:request.watermark,watermark:plan.end,
      windows:1,events:task.resultEventCount,skippedMs:plan.skippedMs,more}
  })
}
