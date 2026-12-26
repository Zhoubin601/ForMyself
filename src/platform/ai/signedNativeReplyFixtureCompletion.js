// Signed ordinary rehearsal only. The authenticated native host owns the
// retained proof, exact pending attempt, credential, and deterministic port.
import { createNativeConfiguredCompletion } from './nativeConfiguredCompletion.js'

export function createSignedNativeReplyFixtureCompletion(options){
  return configuredReply(options,false)
}
// Ordinary app's explicitly configured native transport. Only the native
// product session may resolve its real credential and dispatch; the renderer
// receives the actual bounded response and never an API key.
export function createProductNativeReplyCompletion(options){
  return configuredReply(options,true)
}
function configuredReply({execute,worldId,conversationId,ticket,current},product){
  const scope={worldId,conversationId,ticket}
  const check=()=>{if(!current())throw Object.assign(Error('ABORTED'),{code:'ABORTED'})}
  const bound=async command=>{
    check()
    const result=await execute('chat',{...scope,...command})
    check()
    if(result?.worldId!==worldId||result?.conversationId!==conversationId)throw Error('P7_PROVIDER_RUNTIME_UNAVAILABLE')
    return result
  }
  return createNativeConfiguredCompletion({
    readRuntime:async()=> (await bound({type:product?'readConfiguredNativeReplyRuntime':'readNativeReplyProviderRuntime'})).runtime,
    isCurrent:()=>current()===true,
    transport:async(binding,attemptId,_input,init)=>{
      if(init?.signal?.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})
      const result=await bound({type:product?'dispatchConfiguredNativeReplyProvider':'dispatchNativeReplyProviderFixture',attemptId,bindingJson:JSON.stringify(binding)})
      const response=result.exchange
      if(init?.signal?.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})
      if(product){
        if(!response||response.attemptId!==attemptId||typeof response.body!=='string'
          ||new TextEncoder().encode(response.body).length>2*1024*1024)throw Error('P7_PROVIDER_DISPATCH_REFUSED')
        if(response.errorCode)throw Object.assign(Error(response.errorCode),{code:response.errorCode})
        if(!Number.isSafeInteger(response.status)||response.status<200||response.status>599
          ||!['text/event-stream','application/json'].includes(response.contentType))throw Error('P7_PROVIDER_DISPATCH_REFUSED')
        return new Response([204,205,304].includes(response.status)?null:response.body,{status:response.status,headers:{'content-type':response.contentType}})
      }
      if(!response||response.attemptId!==attemptId||typeof response.body!=='string'||response.body.length>4096
        ||!['text/event-stream','application/json'].includes(response.contentType))throw Error('P7_PROVIDER_DISPATCH_REFUSED')
      return new Response(response.body,{status:200,headers:{'content-type':response.contentType}})
    },
  })
}
