// @ts-check
// Reuse actual SQLite protected memory authorization and conflict review.
// Native retains scope/plan/cursor; renderer never supplies plan/signature.
// All reads and writes use a fixed catalog and current worker authorization.
import {createKanataSqliteDomains} from '../features/chat/storage/sqlite/kanataSqliteDomains.js'
import {assertActor,conversationAccess} from '../features/chat/storage/sqlite/kanataProvenance.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
import {pinned} from './kanataP7SqliteSummaryPlan.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{worldId:string,conversationId:string,instanceId:string}} Scope */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataMemoryConflictPlan} Plan */
/** @typedef {{ownerId:string,scope:Scope,plan:Plan}} Review */
/** @typedef {{stage:'list',scope:Scope,after?:string}|{stage:'preview',scope:Scope,id:string,revision:number}|{stage:'inspect',scope:Scope,id:string}|{stage:'next',state:Review,after:string}|{stage:'confirm',state:Review,decision:'adopt'|'dismiss'}|{stage:'outcome',state:Review,decision:'adopt'|'dismiss'}} Request */
const ownerSql='SELECT user_id FROM dataset_metadata WHERE singleton=1'
const candidateListSql=`SELECT id,revision FROM memories WHERE world_id=? AND conversation_id=? AND owner_type='character' AND owner_id=?
  AND layer='L3' AND status='candidate' AND id>? ORDER BY id LIMIT 11`
const candidateMetadataSql=`SELECT id,revision,status,layer,confidence,CASE WHEN status='deleted' THEN content='（已删除的记忆内容）' ELSE 1 END AS redacted,(SELECT count(*) FROM memory_sources s WHERE s.world_id=memories.world_id AND s.memory_id=memories.id) AS source_count
  FROM memories WHERE world_id=? AND conversation_id=? AND owner_type='character' AND owner_id=? AND id=? AND layer='L3'`
export const nativeMemoryReviewQueries={OWNER:ownerSql,LIST:candidateListSql,METADATA:candidateMetadataSql}
const denied=()=>Object.assign(Error('P7_NATIVE_MEMORY_REVIEW_REFUSED'),{code:'P7_NATIVE_MEMORY_REVIEW_REFUSED'})
/** @param {unknown} ok */
function need(ok){if(!ok)throw denied()}
/** @param {unknown} n @returns {n is number} */
const revision=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=1&&n<Number.MAX_SAFE_INTEGER
/** @param {unknown} n @returns {n is number} */
const count=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=0
/** @param {unknown} a @param {string} expected */
const exact=(a,expected)=>a&&typeof a==='object'&&!Array.isArray(a)&&Object.keys(a).sort().join(',')===expected
/** @param {Plan} a @param {Plan} b */
const samePlan=(a,b)=>a.worldId===b.worldId&&a.instanceId===b.instanceId&&a.memoryId===b.memoryId&&a.revision===b.revision&&a.signature===b.signature&&a.count===b.count
const skipDenied=new Set(['KANATA_MEMORY_CONTEXT_DENIED','KANATA_CONTEXT_SCOPE_DENIED','KANATA_LIFE_PERMISSION_DENIED','KANATA_SOURCE_STALE','KANATA_MEMORY_UNAVAILABLE','KANATA_SOURCE_UNAVAILABLE','KANATA_EVENT_CONTEXT_DENIED'])
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string}} input */
export async function runKanataP7NativeMemoryReview({request,operation,assertOwner,now,id}){
  need(request&&count(now))
  return pinned({operation,assertOwner,tools:{id,clock:()=>now}},async(tx,scoped)=>{
    const domains=createKanataSqliteDomains(scoped,{id,clock:()=>now})
    const owners=await tx.query(ownerSql),ownerId=String(owners[0]?.user_id??'')
    need(owners.length===1&&validId(ownerId))
    const scope=request.stage==='list'||request.stage==='preview'||request.stage==='inspect'?request.scope:request.state?.scope
    need(exact(scope,'conversationId,instanceId,worldId')&&Object.values(scope).every(validId))
    const {worldId,conversationId,instanceId}=scope
    const world=await domains.worlds.get(worldId)
    need(world?.identity.userId===ownerId&&!world.world.archived)
    await assertActor(tx,worldId,instanceId)
    need(await conversationAccess(tx,worldId,conversationId,instanceId))
    /** @param {string} memoryId */
    const metadata=async memoryId=>{
      need(validId(memoryId));const rows=await tx.query(candidateMetadataSql,[worldId,conversationId,instanceId,memoryId]),row=rows[0]
      need(rows.length===1&&row.id===memoryId&&row.layer==='L3'&&revision(row.revision)&&count(row.source_count))
      return {id:String(row.id),revision:Number(row.revision),status:String(row.status),confidence:row.confidence===null?null:String(row.confidence),redacted:Number(row.redacted),sourceCount:Number(row.source_count)}
    }
    /** @param {string} memoryId @param {number} rev */
    const reviewRoot=async(memoryId,rev)=>{
      const meta=await metadata(memoryId)
      need(meta.status==='candidate'&&meta.revision===rev)
      const detail=await domains.memories.managedDetailFor(scope,memoryId)
      need(detail.canManage&&detail.id===memoryId&&detail.layer==='L3'&&detail.status==='candidate'&&detail.revision===rev
        &&typeof detail.key==='string'&&detail.key.length<=4000&&typeof detail.content==='string'&&detail.content.length<=4000)
      return {id:detail.id,key:detail.key,content:detail.content,layer:detail.layer,status:detail.status,revision:detail.revision,sourceCount:meta.sourceCount}
    }
    if(request.stage==='list'){
      need(exact(request,request.after===undefined?'scope,stage':'after,scope,stage')&&(request.after===undefined||validId(request.after)))
      const rows=await tx.query(candidateListSql,[worldId,conversationId,instanceId,request.after??''])
      need(rows.length<=11)
      const entries=[]
      for(const row of rows.slice(0,10)){
        need(validId(row.id)&&revision(row.revision))
        try{
          const root=await reviewRoot(String(row.id),Number(row.revision))
          entries.push({id:root.id,key:root.key,revision:root.revision,sourceCount:root.sourceCount})
        }catch(error){
          if(skipDenied.has(/** @type {{code?:string}} */(error).code??''))continue
          throw error
        }
      }
      return {stage:'list',scope,entries,...(rows.length===11&&{cursor:String(rows[9].id)})}
    }
    if(request.stage==='inspect'){
      need(exact(request,'id,scope,stage')&&validId(request.id))
      const result=await metadata(request.id)
      need(['candidate','active','stale','deleted'].includes(result.status))
      return {stage:'inspect',scope,id:result.id,revision:result.revision,status:result.status,sourceCount:result.sourceCount,
        confirmed:result.status==='active'&&result.confidence==='confirmed',redacted:result.status==='deleted'&&result.redacted===1}
    }
    if(request.stage==='preview'){
      need(exact(request,'id,revision,scope,stage')&&validId(request.id)&&revision(request.revision))
      const root=await reviewRoot(request.id,request.revision)
      const page=await domains.memories.previewConflicts(scope,request.id)
      need(page.plan.worldId===worldId&&page.plan.instanceId===instanceId&&page.plan.memoryId===request.id&&page.plan.revision===request.revision
        &&/^[a-f0-9]{64}$/.test(page.plan.signature)&&count(page.plan.count)&&page.entries.length<=50)
      return {stage:'preview',state:{ownerId,scope,plan:page.plan},root,entries:page.entries,...(page.cursor&&{cursor:page.cursor.after})}
    }
    const state=request.state
    need(exact(state,'ownerId,plan,scope')&&state.ownerId===ownerId&&exact(state.plan,'count,instanceId,memoryId,revision,signature,worldId'))
    const plan=state.plan
    need(plan.worldId===worldId&&plan.instanceId===instanceId&&validId(plan.memoryId)&&revision(plan.revision)&&/^[a-f0-9]{64}$/.test(plan.signature)&&count(plan.count))
    if(request.stage==='next'){
      need(exact(request,'after,stage,state')&&validId(request.after))
      await reviewRoot(plan.memoryId,plan.revision)
      const page=await domains.memories.previewConflicts(scope,plan.memoryId,{plan,after:request.after})
      need(samePlan(page.plan,plan)&&page.entries.length<=50)
      return {stage:'next',entries:page.entries,...(page.cursor&&{cursor:page.cursor.after})}
    }
    need(exact(request,'decision,stage,state')&&['adopt','dismiss'].includes(request.decision))
    const expectedStatus=request.decision==='adopt'?'active':'deleted'
    if(request.stage==='confirm'){
      await reviewRoot(plan.memoryId,plan.revision)
      const fresh=await domains.memories.previewConflicts(scope,plan.memoryId)
      need(samePlan(fresh.plan,plan))
      if(request.decision==='adopt')await domains.memories.confirmConflicts(scope,plan,id())
      else await domains.memories.delete(worldId,plan.memoryId,plan.revision)
    }else need(request.stage==='outcome')
    const result=await metadata(plan.memoryId)
    need(result.status===expectedStatus&&result.revision===plan.revision+1&&result.redacted===1&&(expectedStatus!=='active'||result.confidence==='confirmed'))
    if(expectedStatus==='active'){
      const detail=await domains.memories.managedDetailFor(scope,plan.memoryId)
      need(detail.canManage&&detail.status==='active'&&detail.revision===result.revision)
    }
    return {stage:request.stage,scope,id:result.id,revision:result.revision,status:result.status,sourceCount:result.sourceCount}
  })
}
