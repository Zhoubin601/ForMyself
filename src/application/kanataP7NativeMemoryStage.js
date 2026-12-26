// @ts-check
// Signed native-owned stage candidate for ACTUAL bounded L3 candidate memory planning,
// dispatch and settlement. Existing signed summary stage remains independent.
// No renderer registration, provider transport or production admission.
import {beginKanataP7SqliteMemory,verifyKanataP7SqliteMemoryDispatch,recordKanataP7SqliteMemoryAttempt,finishKanataP7SqliteMemory,failKanataP7SqliteMemory,readKanataP7SqliteMemoryOutcome} from './kanataP7SqliteMemoryPlan.js'
import {attemptShape} from './kanataP7NativeSummaryStage.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'
/** @typedef {Parameters<typeof verifyKanataP7SqliteMemoryDispatch>[1]} Prepared */
/** @typedef {import('../platform/ai/completionTypes').CompletionAttempt} Attempt */
/** @typedef {{ownerId:string,prepared:Prepared}} State */
/** @typedef {{stage:'begin',worldId:string,conversationId:string,instanceId:string} |
 * {stage:'prepare'|'fail'|'outcome',state:State} |
 * {stage:'pending'|'settle',state:State,attempt:Attempt,dispatchReceipt?:string} |
 * {stage:'dispatch',state:State,attemptId:string} |
 * {stage:'complete',state:State,attemptId:string,response:string}} Request */
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
const refused=()=>Error('P7_NATIVE_ACTUAL_MEMORY_REFUSED')
/** @param {unknown} ok */
function need(ok){if(!ok)throw refused()}
/** @param {unknown} n */
const safe=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=0
const ownerSql='SELECT user_id FROM dataset_metadata WHERE singleton=1'
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string}} input */
export async function runKanataP7NativeMemoryStage({request,operation,assertOwner,now,id}){
  assertOwner();need(request&&safe(now))
  return operation.transaction(async raw=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const tx={async query(sql,args){assertOwner();const rows=await raw.query(sql,args);assertOwner();return rows},
      async execute(sql,args){assertOwner();const result=await raw.execute(sql,args);assertOwner();return result}}
    /** @type {Operation} */
    const scoped={transaction:async work=>{assertOwner();const result=await work(tx);assertOwner();return result},health:()=>{throw refused()}}
    const base={operation:scoped,assertOwner,tools:{id,clock:()=>now}}
    const owners=await tx.query(ownerSql),ownerId=String(owners[0]?.user_id??'')
    need(owners.length===1&&validId(ownerId))
    if(request.stage==='begin'){
      need(Object.keys(request).sort().join(',')==='conversationId,instanceId,stage,worldId')
      const {worldId,conversationId,instanceId}=request
      const prepared=await beginKanataP7SqliteMemory({...base,scope:{worldId,conversationId,instanceId},options:{automatic:true,force:false}})
      if(!prepared)return {stage:'begin',status:'not-needed',worldId,conversationId,instanceId}
      return {stage:'begin',status:'ready',state:{ownerId,prepared}}
    }
    const shapes={prepare:'stage,state',fail:'stage,state',outcome:'stage,state',
      pending:'attempt,stage,state',settle:request.stage==='settle'&&request.dispatchReceipt!==undefined?'attempt,dispatchReceipt,stage,state':'attempt,stage,state',
      dispatch:'attemptId,stage,state',complete:'attemptId,response,stage,state'}
    need(Object.keys(request).sort().join(',')===shapes[request.stage])
    const state=request.state;need(state&&Object.keys(state).sort().join(',')==='ownerId,prepared'&&state.ownerId===ownerId)
    const prepared=state.prepared,pin=prepared?.pin
    need(prepared&&Object.keys(prepared).sort().join(',')==='options,pin,prompt,signature'
      &&pin&&Object.keys(pin).sort().join(',')==='attempt,conversationId,instanceId,leaseUntil,taskId,worldId'
      &&[pin.worldId,pin.conversationId,pin.instanceId,pin.taskId].every(validId)&&safe(pin.attempt)&&pin.attempt>=1&&safe(pin.leaseUntil)
      &&typeof prepared.signature==='string'&&/^[a-f0-9]{64}$/.test(prepared.signature)
      &&prepared.options.automatic===true&&prepared.options.force===false&&Array.isArray(prepared.prompt))
    /** @param {string} attemptId */
    const receipt=attemptId=>sha256Text(JSON.stringify(['memory',ownerId,pin.worldId,pin.conversationId,pin.instanceId,pin.taskId,pin.attempt,pin.leaseUntil,prepared.signature,attemptId]))
    if(request.stage==='prepare'){
      const proof=await verifyKanataP7SqliteMemoryDispatch(base,prepared)
      return {stage:'prepare',...proof,messages:prepared.prompt}
    }
    if(request.stage==='pending'||request.stage==='settle'){
      attemptShape(request.attempt,need)
      if(request.stage==='pending')need(request.attempt.status==='pending')
      else{
        need(request.attempt.status!=='pending')
        if(request.attempt.status==='succeeded')need(request.dispatchReceipt===receipt(request.attempt.id))
      }
      const result=await recordKanataP7SqliteMemoryAttempt(base,prepared,request.attempt)
      return {stage:request.stage,...result}
    }
    if(request.stage==='dispatch'){
      need(validId(request.attemptId))
      const proof=await verifyKanataP7SqliteMemoryDispatch(base,prepared,request.attemptId)
      return {stage:'dispatch',status:'ready',...proof,attemptId:request.attemptId,dispatchReceipt:receipt(request.attemptId)}
    }
    if(request.stage==='complete'){
      need(validId(request.attemptId)&&typeof request.response==='string'&&request.response.length<=64000)
      const result=await finishKanataP7SqliteMemory(base,prepared,request.attemptId,request.response)
      return {stage:'complete',...result}
    }
    if(request.stage==='fail'){
      const result=await failKanataP7SqliteMemory(base,prepared);return {stage:'fail',...result}
    }
    if(request.stage==='outcome'){
      const result=await readKanataP7SqliteMemoryOutcome({...base,scope:{worldId:pin.worldId,conversationId:pin.conversationId,instanceId:pin.instanceId},taskId:pin.taskId})
      return {stage:'outcome',...result}
    }
    throw refused()
  })
}
