// @ts-check
// Explicit foreground signed native role insight; unlike the safe reminder,
// bounded authorized weight data is included. Caller supplies the transport
// and must revoke on lock/background. No external provider default.
const fail=()=>Error('P7_WEIGHT_INSIGHT_REFUSED')
/** @typedef {{execute:(module:string,command:unknown)=>Promise<any>,complete:(options:import('../platform/ai/completionTypes').CompletionOptions)=>Promise<{content:string,attemptId:string}>,signal:AbortSignal,current:()=>boolean}} InsightOptions */
/** @param {InsightOptions} options */
export async function runKanataP7NativeWeightInsight(options){return runInsight(options,'weight')}
/** @param {InsightOptions&{moduleId:'mood'|'savings'}} options */
export async function runKanataP7NativeAdditionalLifeInsight(options){
  if(options.moduleId!=='mood'&&options.moduleId!=='savings')throw fail()
  return runInsight(options,options.moduleId)
}
/** @param {InsightOptions&{moduleId:'schedule'|'todo'}} options */
export async function runKanataP7NativeRecurringLifeInsight(options){
  if(options.moduleId!=='schedule'&&options.moduleId!=='todo')throw fail()
  return runInsight(options,options.moduleId)
}
/** @param {InsightOptions&{moduleId:'home'|'reports'}} options */
export async function runKanataP7NativeAggregateLifeInsight(options){
  if(options.moduleId!=='home'&&options.moduleId!=='reports')throw fail()
  return runInsight(options,options.moduleId)
}
/** @param {InsightOptions} options @param {'weight'|'mood'|'savings'|'schedule'|'todo'|'home'|'reports'} moduleId */
async function runInsight({execute,complete,signal,current},moduleId){
  const types=moduleId==='weight'?{prepare:'prepareWeightInsight',verify:'verifyWeightInsightDispatch',record:'recordWeightInsightAttempt',finish:'finishWeightInsight'}:
    (moduleId==='mood'||moduleId==='savings')?{prepare:'prepareAdditionalLifeInsight',verify:'verifyAdditionalLifeInsightDispatch',record:'recordAdditionalLifeInsightAttempt',finish:'finishAdditionalLifeInsight'}:
    (moduleId==='schedule'||moduleId==='todo')?{prepare:'prepareRecurringLifeInsight',verify:'verifyRecurringLifeInsightDispatch',record:'recordRecurringLifeInsightAttempt',finish:'finishRecurringLifeInsight'}:
    {prepare:'prepareAggregateLifeInsight',verify:'verifyAggregateLifeInsightDispatch',record:'recordAggregateLifeInsightAttempt',finish:'finishAggregateLifeInsight'}
  const check=()=>{if(signal.aborted||!current())throw Error('ABORTED')}
  const call=async (/** @type {Record<string,unknown>} */ command)=>{
    check();const result=await execute('chat',{...command,moduleId});check()
    if(result?.moduleId!==moduleId)throw fail()
    return result
  }
  const prepared=await call({type:types.prepare})
  if(prepared.status!=='ready'){
    if(!['unselected','unavailable','permission-required'].includes(prepared.status))throw fail()
    return {status:prepared.status,body:'',recorded:false}
  }
  if(!prepared.ticket||!Array.isArray(prepared.messages)||prepared.messages.length!==2)throw fail()
  let pending=null,succeeded=null,count=0,recording=false,refused=false
  const seen=new Set()
  const result=await complete({messages:prepared.messages,signal,stream:false,maxTokens:512,
    beforeTransport:async()=>{
      check()
      if(refused||recording||!pending||succeeded)throw fail()
      const admission=await call({type:types.verify,ticket:prepared.ticket,attemptId:pending})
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
        const receipt=await call({type:types.record,ticket:prepared.ticket,attemptJson:JSON.stringify(attempt)})
        if(refused||receipt.attemptId!==id||receipt.status!==status)throw fail()
        if(status==='pending'){pending=id;seen.add(id)}
        else{pending=null;if(status==='succeeded')succeeded=id}
      }catch(error){refused=true;throw error}
      finally{recording=false}
    }})
  check()
  if(refused||recording||pending||!succeeded||result.attemptId!==succeeded)throw fail()
  const body=typeof result.content==='string'?result.content.trim():''
  if(!body||body.length>4000||/[\u0000\ud800-\udfff]/u.test(body))throw fail()
  const finished=await call({type:types.finish,ticket:prepared.ticket,responseContent:body})
  if(finished.status!=='succeeded'||finished.body!==body)throw fail()
  return {status:'succeeded',body,recorded:true}
}
