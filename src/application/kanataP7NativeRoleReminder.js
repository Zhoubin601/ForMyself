// @ts-check
import {isRoleReminderModule,selectRoleReminder} from '../services/kanataRoleReminderTemplates.js'

// Actual protected transport orchestration for the native rehearsal.
// The native worker owns role/grant, ticket, deadline and durable accounting.
// No provider default, credential, memory, life record or notification dispatch.
const fail=()=>Error('P7_ROLE_REMINDER_REFUSED')
/** @param {{execute:(module:string,command:unknown)=>Promise<any>,complete:(options:import('../platform/ai/completionTypes').CompletionOptions)=>Promise<{content:string,attemptId:string}>,moduleId:string,signal:AbortSignal,current:()=>boolean}} options */
export async function runKanataP7NativeRoleReminder({execute,complete,moduleId,signal,current}){
  if(!isRoleReminderModule(moduleId))throw fail()
  const check=()=>{if(signal.aborted||!current())throw Error('ABORTED')}
  const call=async (/** @type {Record<string,unknown>} */ command)=>{
    check();const result=await execute('chat',{...command,moduleId});check()
    if(result?.moduleId!==moduleId)throw fail()
    return result
  }
  const prepared=await call({type:'prepareLifeReminder'})
  if(prepared.status!=='ready'){
    if(!['unselected','unavailable','permission-required'].includes(prepared.status))throw fail()
    return {status:prepared.status,body:'',recorded:false}
  }
  if(!prepared.ticket||!Array.isArray(prepared.messages)||prepared.messages.length!==2)throw fail()
  let pending=null,succeeded=null,count=0,recording=false,refused=false
  const seen=new Set()
  const result=await complete({messages:prepared.messages,signal,stream:false,maxTokens:64,
    beforeTransport:async()=>{
      check()
      if(refused||recording||!pending||succeeded)throw fail()
      const admission=await call({type:'verifyLifeReminderDispatch',ticket:prepared.ticket,attemptId:pending})
      if(admission.attemptId!==pending||admission.status!=='ready')throw Object.assign(Error('LIFE_PERMISSION_REVISED'),{code:'LIFE_PERMISSION_REVISED'})
      return admission.attemptId
    },
    onAttempt:async attempt=>{
      if(refused||recording||succeeded){refused=true;throw fail()}
      recording=true
      try{
        check()
        const {id,status}=attempt
        if(typeof id!=='string'||!id)throw fail()
        if(status==='pending'){
          if(pending||seen.has(id)||++count>2)throw fail()
        }else if(!pending||pending!==id||!['succeeded','failed'].includes(status))throw fail()
        const receipt=await call({type:'recordLifeReminderAttempt',ticket:prepared.ticket,attemptJson:JSON.stringify(attempt)})
        if(refused||receipt.attemptId!==id||receipt.status!==status)throw fail()
        if(status==='pending'){pending=id;seen.add(id)}
        else{pending=null;if(status==='succeeded')succeeded=id}
      }catch(error){refused=true;throw error}
      finally{recording=false}
    }})
  check()
  if(refused||recording||pending||!succeeded||result.attemptId!==succeeded)throw fail()
  const selection=typeof result.content==='string'?result.content.trim():''
  const safe=selectRoleReminder(moduleId,selection)
  if(!safe)throw fail()
  const finished=await call({type:'finishLifeReminder',ticket:prepared.ticket,selection})
  if(finished.status!=='succeeded'||finished.body!==safe)throw fail()
  return {status:'succeeded',body:safe,recorded:true}
}
