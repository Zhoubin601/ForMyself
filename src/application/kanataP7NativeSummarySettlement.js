// @ts-check
// Detached authenticated summary settlement. Reuse existing task lease and
// memory repository policy. No provider invocation, planning or registration.
import { parseKanataMemoryTaskResponse } from '../features/chat/experience/kanataMemory.js'
import { createKanataAutonomyRepository } from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'

/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{worldId:string,conversationId:string,instanceId:string,taskId:string,attempt:number,leaseUntil:number}} Pin */
/** @param {unknown} ok */
function requireSummary(ok) {
  if(!ok)throw Error('P7_SUMMARY_SETTLEMENT_REFUSED')
}

/** A null model response represents a failed provider call; no renderer-supplied
 * error text, source list, memory content outside the model response or authority
 * is accepted. The pin and clock/ID generator belong to the native owner.
 * @param {{pin:Pin,response:string|null,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function settleKanataP7NativeSummary({pin,response,operation,assertOwner,tools}) {
  assertOwner()
  requireSummary(pin&&Object.keys(pin).sort().join(',')==='attempt,conversationId,instanceId,leaseUntil,taskId,worldId')
  const {worldId,conversationId,instanceId,taskId,attempt,leaseUntil}=pin
  requireSummary([worldId,conversationId,instanceId,taskId].every(validId)&&Number.isSafeInteger(attempt)&&attempt>=1
    &&Number.isSafeInteger(leaseUntil)&&leaseUntil>tools.clock()&&(response===null||typeof response==='string'))
  return operation.transaction(async tx=>{
    assertOwner()
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={
      async query(sql,args){assertOwner();const rows=await tx.query(sql,args);assertOwner();return rows},
      async execute(sql,args){assertOwner();const result=await tx.execute(sql,args);assertOwner();return result},
    }
    const tasks=createKanataAutonomyRepository({
      transaction:async action=>{assertOwner();const result=await action(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_SUMMARY_HEALTH_NOT_AVAILABLE')},
    },tools)
    const header=await tasks.taskHeader(worldId,taskId)
    if(!header)throw Error('P7_SUMMARY_SETTLEMENT_REFUSED')
    requireSummary(header?.kind==='summary'&&header.state==='running'&&header.conversationId===conversationId
      &&header.instanceId===instanceId&&header.attempt===attempt&&header.leaseUntil===leaseUntil
      &&header.sourceCount>0&&header.sourceCount<=80&&header.resultMemoryCount===0&&header.resultEventCount===0)
    const lease={attempt,leaseUntil}
    /** @param {string} errorCode */
    const fail=async errorCode=>{
      const result=await tasks.finish(worldId,taskId,lease,{status:'failed',errorCode})
      requireSummary(result.id===taskId&&result.state==='failed'&&result.leaseUntil===0
        &&result.resultMemoryCount===0&&result.resultEventCount===0)
      assertOwner()
      return Object.freeze({taskId,attempt,state:'failed',errorCode})
    }
    if(response===null)return fail('MEMORY_GENERATION_FAILED')
    let summary
    try{
      const [item]=parseKanataMemoryTaskResponse('summary',conversationId,response)
      if(!item||typeof item.content!=='string'||!item.content.trim()||item.content.length>4000)
        return fail('INVALID_MEMORY_CONTENT')
      summary=item.content
    }catch(error){
      // Only parser failure is recoverable here. Never convert SQL, owner or
      // source errors into success or a failed task outside the transaction.
      const code=error&&typeof error==='object'&&'code' in error?error.code:null
      if(code==='MEMORY_RESPONSE_TOO_LARGE'||code==='INVALID_MEMORY_RESPONSE')return fail(code)
      throw error
    }
    const first=await tasks.taskSources(worldId,taskId)
    const sourceRefs=[...first.entries]
    if(first.cursor){
      const second=await tasks.taskSources(worldId,taskId,first.cursor)
      requireSummary(!second.cursor);sourceRefs.push(...second.entries)
    }
    requireSummary(sourceRefs.length===header.sourceCount)
    let generationKey=header.idempotencyKey
    if(generationKey===null){
      let raw='',cursor
      do{
        const part=await tasks.taskJsonChunk(worldId,taskId,'idempotencyKey',cursor)
        raw+=part.part;requireSummary(raw.length<=64000);cursor=part.cursor??undefined
      }while(cursor)
      generationKey=JSON.parse(raw)
    }
    requireSummary(typeof generationKey==='string'&&generationKey.length<=64000)
    /** @type {import('../features/chat/domain/kanataTypes').Memory} */
    const memory={id:tools.id(),worldId,ownerType:'character',ownerId:instanceId,layer:'L2',
      key:'summary:'+taskId,content:summary,sourceRefs,status:'active',revision:1,visibility:'private',
      knownBy:[instanceId],conversationId,generationKey:/** @type {string} */(generationKey),confidence:'inference'}
    const result=await tasks.finish(worldId,taskId,lease,{status:'succeeded',events:[],memories:[memory]})
    requireSummary(result.state==='succeeded'&&result.leaseUntil===0&&result.resultMemoryCount===1&&result.resultEventCount===0)
    assertOwner()
    return Object.freeze({taskId,attempt,state:'succeeded',errorCode:null})
  })
}
