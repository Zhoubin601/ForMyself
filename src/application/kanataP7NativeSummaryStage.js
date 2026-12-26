// @ts-check
// Signed native-owned stage candidate for ACTUAL bounded summary planning,
// dispatch and settlement. Existing one-source fixture remains independent.
// No renderer registration, provider transport or production admission.
import {beginKanataP7SqliteSummary,verifyKanataP7SqliteSummaryDispatch,recordKanataP7SqliteSummaryAttempt,finishKanataP7SqliteSummary,failKanataP7SqliteSummary,readKanataP7SqliteSummaryOutcome} from './kanataP7SqliteSummaryPlan.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'
/** @typedef {Parameters<typeof verifyKanataP7SqliteSummaryDispatch>[0]['prepared']} Prepared */
/** @typedef {import('../platform/ai/completionTypes').CompletionAttempt} Attempt */
/** @typedef {{ownerId:string,prepared:Prepared}} State */
/** @typedef {{stage:'begin',worldId:string,conversationId:string,instanceId:string,automatic?:true} |
 * {stage:'prepare'|'fail'|'outcome',state:State} |
 * {stage:'pending'|'settle',state:State,attempt:Attempt,dispatchReceipt?:string} |
 * {stage:'dispatch',state:State,attemptId:string} |
 * {stage:'complete',state:State,attemptId:string,response:string}} Request */
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
const refused=()=>Error('P7_NATIVE_ACTUAL_SUMMARY_REFUSED')
/** @param {unknown} ok */
function need(ok){if(!ok)throw refused()}
/** @param {unknown} n */
const safe=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=0
const ownerSql='SELECT user_id FROM dataset_metadata WHERE singleton=1'
/** @param {Attempt} dto @param {(ok:unknown)=>void} [assert] */
export function attemptShape(dto,assert=need){
  assert(dto&&Object.keys(dto).sort().join(',')==='errorCode,estimatedInputTokens,estimatedOutputTokens,finishReason,finishedAt,id,model,officialProvider,startedAt,status,transport,usage')
  assert(validId(dto.id)&&dto.transport==='json'&&/^[a-zA-Z0-9._:/-]{1,100}$/.test(dto.model)
    &&typeof dto.officialProvider==='boolean'&&safe(dto.startedAt)&&safe(dto.estimatedInputTokens)&&dto.estimatedInputTokens<=128000
    &&safe(dto.estimatedOutputTokens)&&dto.estimatedOutputTokens<=1024*1024&&typeof dto.finishReason==='string'&&dto.finishReason.length<=128
    &&typeof dto.errorCode==='string'&&dto.errorCode.length<=128)
  if(dto.status==='pending')assert(dto.finishedAt===null&&dto.usage===null&&dto.errorCode===''&&dto.finishReason===''&&dto.estimatedOutputTokens===0)
  else{
    assert(['succeeded','failed'].includes(dto.status)&&safe(dto.finishedAt)&&Number(dto.finishedAt)>=dto.startedAt
      &&(dto.status==='failed'?dto.errorCode.length>0:dto.errorCode===''))
    if(dto.usage!==null)assert(Object.keys(dto.usage).sort().join(',')==='cacheHitTokens,completionTokens,promptTokens'
      &&safe(dto.usage.promptTokens)&&safe(dto.usage.completionTokens)&&(dto.usage.cacheHitTokens===null||safe(dto.usage.cacheHitTokens)))
  }
}
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string}} input */
export async function runKanataP7NativeSummaryStage({request,operation,assertOwner,now,id}){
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
      const automatic=request.automatic===true
      need(Object.keys(request).sort().join(',')===(automatic?'automatic,conversationId,instanceId,stage,worldId':'conversationId,instanceId,stage,worldId'))
      const {worldId,conversationId,instanceId}=request
      const prepared=await beginKanataP7SqliteSummary({...base,scope:{worldId,conversationId,instanceId},options:{automatic,force:!automatic}})
      if(!prepared)return {stage:'begin',status:'not-needed',worldId,conversationId,instanceId}
      return {stage:'begin',status:'ready',state:{ownerId,prepared}}
    }
    const shapes={prepare:'stage,state',fail:'stage,state',outcome:'stage,state',
      pending:'attempt,stage,state',settle:request.stage==='settle'&&request.dispatchReceipt!==undefined?'attempt,dispatchReceipt,stage,state':'attempt,stage,state',
      dispatch:'attemptId,stage,state',complete:'attemptId,response,stage,state'}
    need(Object.keys(request).sort().join(',')===shapes[request.stage])
    const state=request.state;need(state&&Object.keys(state).sort().join(',')==='ownerId,prepared'&&state.ownerId===ownerId)
    const prepared=state.prepared,pin=prepared?.pin
    need(pin&&Object.keys(pin).sort().join(',')==='attempt,conversationId,instanceId,leaseUntil,taskId,worldId'
      &&[pin.worldId,pin.conversationId,pin.instanceId,pin.taskId].every(validId)&&safe(pin.attempt)&&pin.attempt>=1&&safe(pin.leaseUntil)
      &&typeof prepared.signature==='string'&&/^[a-f0-9]{64}$/.test(prepared.signature)
      &&((prepared.options.automatic===false&&prepared.options.force===true)||(prepared.options.automatic===true&&prepared.options.force===false))&&Array.isArray(prepared.prompt))
    const scopedInput={...base,prepared}
    /** @param {string} attemptId */
    const receipt=attemptId=>sha256Text(JSON.stringify([ownerId,pin.worldId,pin.conversationId,pin.instanceId,pin.taskId,pin.attempt,pin.leaseUntil,prepared.signature,attemptId]))
    if(request.stage==='prepare'){
      const proof=await verifyKanataP7SqliteSummaryDispatch(scopedInput)
      return {stage:'prepare',...proof,messages:prepared.prompt}
    }
    if(request.stage==='pending'||request.stage==='settle'){
      attemptShape(request.attempt)
      if(request.stage==='pending')need(request.attempt.status==='pending')
      else{
        need(request.attempt.status!=='pending')
        if(request.attempt.status==='succeeded')need(request.dispatchReceipt===receipt(request.attempt.id))
      }
      const result=await recordKanataP7SqliteSummaryAttempt({...scopedInput,usage:request.attempt})
      return {stage:request.stage,...result}
    }
    if(request.stage==='dispatch'){
      need(validId(request.attemptId))
      const proof=await verifyKanataP7SqliteSummaryDispatch({...scopedInput,pendingAttemptId:request.attemptId})
      return {stage:'dispatch',status:'ready',...proof,attemptId:request.attemptId,dispatchReceipt:receipt(request.attemptId)}
    }
    if(request.stage==='complete'){
      need(validId(request.attemptId)&&typeof request.response==='string'&&request.response.length<=64000)
      const result=await finishKanataP7SqliteSummary({...scopedInput,attemptId:request.attemptId,response:request.response})
      return {stage:'complete',...result}
    }
    if(request.stage==='fail'){
      const result=await failKanataP7SqliteSummary(scopedInput);return {stage:'fail',...result}
    }
    if(request.stage==='outcome'){
      const result=await readKanataP7SqliteSummaryOutcome({...base,scope:{worldId:pin.worldId,conversationId:pin.conversationId,instanceId:pin.instanceId},taskId:pin.taskId})
      return {stage:'outcome',...result}
    }
    throw refused()
  })
}
