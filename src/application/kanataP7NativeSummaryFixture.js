// @ts-check
// Signed disposable-only fixture seed/claim computation. This is not product
// summary planning or provider invocation. Native must choose and pin actual
// synthetic source rows, actor, task and owner before calling it.
import { createKanataAutonomyRepository } from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import { createKanataMemoryRepository } from '../features/chat/storage/sqlite/kanataMemoryRepository.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{worldId:string,conversationId:string,instanceId:string,taskId:string,sourceId:string,sourceRevision:number,priorId:string}} Binding */
/** @param {unknown} ok */
function requireFixture(ok){if(!ok)throw Error('P7_SUMMARY_FIXTURE_REFUSED')}

/** @param {{binding:Binding,seed:boolean,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function prepareKanataP7NativeSummaryFixture({binding,seed,operation,assertOwner,tools}){
  assertOwner()
  requireFixture(binding&&Object.keys(binding).sort().join(',')==='conversationId,instanceId,priorId,sourceId,sourceRevision,taskId,worldId')
  const {worldId,conversationId,instanceId,taskId,sourceId,sourceRevision,priorId}=binding
  requireFixture([worldId,conversationId,instanceId,taskId,sourceId,priorId].every(validId)
    &&taskId!==priorId&&taskId.length<=120&&typeof seed==='boolean'&&Number.isSafeInteger(sourceRevision)&&sourceRevision>=1)
  return operation.transaction(async tx=>{
    assertOwner()
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={
      async query(sql,args){assertOwner();const value=await tx.query(sql,args);assertOwner();return value},
      async execute(sql,args){assertOwner();const value=await tx.execute(sql,args);assertOwner();return value},
    }
    /** @type {Operation} */
    const op={transaction:async action=>{assertOwner();const value=await action(guarded);assertOwner();return value},
      health:()=>{throw Error('P7_SUMMARY_HEALTH_NOT_AVAILABLE')}}
    const tasks=createKanataAutonomyRepository(op,tools),memories=createKanataMemoryRepository(op,tools.id)
    const now=tools.clock(),sourceRefs=[{messageId:sourceId,revision:sourceRevision}]
    requireFixture(Number.isSafeInteger(now)&&now>=0&&Number.isSafeInteger(now+120000))
    const prior=await tasks.taskHeader(worldId,taskId)
    if(seed){
      requireFixture(!prior)
      await memories.save({id:priorId,worldId,ownerType:'character',ownerId:instanceId,layer:'L2',
        key:'prior-summary:'+taskId,content:'之前有效的摘要',sourceRefs,status:'active',revision:1,visibility:'private',
        knownBy:[instanceId],conversationId},null)
      await tasks.enqueue({id:taskId,worldId,conversationId,instanceId,kind:'summary',state:'pending',sourceRefs,
        sourceRevision,attempt:0,notBefore:now,leaseUntil:0,idempotencyKey:'p7-summary:'+taskId,resultEventIds:[]})
    }else{
      requireFixture(prior?.kind==='summary'&&prior.state==='failed'&&prior.conversationId===conversationId
        &&prior.instanceId===instanceId&&prior.sourceCount===1&&prior.sourceRevision===sourceRevision
        &&prior.resultMemoryCount===0&&prior.resultEventCount===0&&prior.idempotencyKey==='p7-summary:'+taskId)
      const page=await tasks.taskSources(worldId,taskId)
      requireFixture(!page.cursor&&page.entries.length===1&&page.entries[0].messageId===sourceId&&page.entries[0].revision===sourceRevision)
    }
    const claimed=await tasks.claim(worldId,taskId,now,now+120000)
    requireFixture(claimed.id===taskId&&claimed.state==='running'&&claimed.leaseUntil===now+120000)
    assertOwner()
    return Object.freeze({taskId,attempt:claimed.attempt,leaseUntil:claimed.leaseUntil,state:'running'})
  })
}
