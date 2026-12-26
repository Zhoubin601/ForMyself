// @ts-check
// Signed disposable native owner event management candidate. The native owner
// supplies the exact previously reviewed plan and cursor, not the renderer.
// The existing SQLite domain controls all causal replay and audit writes.
import { createKanataEventRepository,ownerActivityIdentity } from '../features/chat/storage/sqlite/kanataEventRepository.js'
import { eventPlanDdl,eventPlanWrites } from '../features/chat/storage/sqlite/kanataEventPlanOrder.js'
import { eventRevocationQueries } from '../features/chat/storage/sqlite/kanataEventRevocation.js'
import { assertWritableWorld } from '../features/chat/storage/sqlite/kanataWorldRepository.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataEventRevocationPlan} Plan */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataEventRevocationCursor} Cursor */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataEventRevocationDecision} Decision */
/** @typedef {{stage:'preview',worldId:string,eventId:string,cursor?:Cursor}|{stage:'confirm',worldId:string,eventId:string,plan:Plan,decision?:Decision,summary?:string}} Request */
export const eventManagementOutcomeAuditProof="SELECT count(*) AS n FROM event_audits WHERE world_id=? AND event_id=? AND previous_revision=? AND next_revision=? AND json_extract(next_json,'$.status')='revoked' AND json_extract(extensions_json,'$.revocationSignature') IS NOT NULL"
export const eventManagementOutcomeReplacementProof='SELECT status,revision,replaces_event_id FROM world_events WHERE world_id=? AND id=?'
export const eventManagementAuditProof="SELECT count(*) AS n FROM event_audits WHERE world_id=? AND event_id=? AND previous_revision=? AND next_revision=? AND json_extract(extensions_json,'$.revocationSignature')=?"
export const eventManagementReplacementProof='SELECT status,revision,replaces_event_id,substr(summary,1,2001) AS summary FROM world_events WHERE world_id=? AND id=?'
const refused=()=>Error('P7_EVENT_MANAGEMENT_REFUSED')
/** @param {unknown} ok */
function need(ok){if(!ok)throw refused()}
/** @param {unknown} n */
const safe=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=0
/** @param {Plan} plan @param {string} worldId @param {string} eventId */
function checkPlan(plan,worldId,eventId){
  need(plan&&Object.keys(plan).sort().join(',')==='eventId,impact,revokeCount,rootRevision,signature,uncertainCount,worldId'
    &&plan.worldId===worldId&&plan.eventId===eventId&&safe(plan.rootRevision)&&plan.rootRevision>=1
    &&safe(plan.revokeCount)&&plan.revokeCount>=1&&safe(plan.uncertainCount)&&/^[a-f0-9]{64}$/.test(plan.signature)
    &&plan.impact&&Object.keys(plan.impact).sort().join(',')==='additionalReviewMemories,additionalReviewRelationships,revokeMemories,revokeRelationships'
    &&Object.values(plan.impact).every(safe))
}
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string,commandId:string}} input */
export async function runKanataP7NativeEventManagement({request,operation,assertOwner,now,id,commandId}){
  assertOwner()
  need(request&&(request.stage==='preview'||request.stage==='confirm')&&validId(request.worldId)&&validId(request.eventId)&&validId(commandId)&&safe(now))
  const {worldId,eventId}=request
  return operation.transaction(async raw=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const tx={async query(sql,args){assertOwner();const value=await raw.query(sql,args);assertOwner();return value},
      async execute(sql,args){assertOwner();if(request.stage==='preview')need([...eventPlanDdl,...eventPlanWrites].includes(sql));const value=await raw.execute(sql,args);assertOwner();return value}}
    /** @type {Operation} */
    const scoped={transaction:async fn=>{assertOwner();const value=await fn(tx);assertOwner();return value},health:()=>{throw refused()}}
    const owner=await tx.query(ownerActivityIdentity,[worldId])
    need(owner.length===1)
    await assertWritableWorld(tx,worldId)
    const events=createKanataEventRepository(scoped,{id,clock:()=>now})
    if(request.stage==='preview'){
      need(Object.keys(request).sort().join(',')===(request.cursor?'cursor,eventId,stage,worldId':'eventId,stage,worldId'))
      if(request.cursor){need(Object.keys(request.cursor).sort().join(',')==='after,plan'&&validId(request.cursor.after));checkPlan(request.cursor.plan,worldId,eventId)}
      const result=await events.openRevocation(worldId,eventId,request.cursor,30)
      checkPlan(result.plan,worldId,eventId)
      need(result.entries.length<=30&&(!result.cursor||result.entries.length===30))
      assertOwner();return {stage:'preview',...result}
    }
    need(request.stage==='confirm'&&Object.keys(request).every(key=>['stage','worldId','eventId','plan','decision','summary'].includes(key)))
    checkPlan(request.plan,worldId,eventId)
    const decision=request.decision
    need(decision===undefined||decision==='keep-independent'||decision==='mark-needs-review')
    need(!request.plan.uncertainCount||decision!==undefined)
    const summary=request.summary
    need(summary===undefined||(typeof summary==='string'&&summary===summary.trim()&&summary.length>0&&summary.length<=2000))
    const result=summary===undefined?await events.confirmRevocation(request.plan,decision,commandId)
      :await events.correctConfirmed(request.plan,decision,commandId,summary)
    need(result.revoked===request.plan.revokeCount&&result.needsReview===(decision==='mark-needs-review'?request.plan.uncertainCount:0))
    const originals=await tx.query(eventRevocationQueries[0],[worldId,eventId])
    need(originals.length===1&&originals[0].status==='revoked'&&originals[0].revision===request.plan.rootRevision+1)
    if('id' in result){
      if(typeof result.id!=='string'||!validId(result.id))throw refused()
      const replacements=await tx.query(eventManagementReplacementProof,[worldId,result.id])
      need(replacements.length===1&&replacements[0].status==='candidate'&&replacements[0].revision===1&&replacements[0].summary===summary&&replacements[0].replaces_event_id===eventId)
    }
    assertOwner();return {stage:'confirm',worldId,eventId,...result}
  })
}
