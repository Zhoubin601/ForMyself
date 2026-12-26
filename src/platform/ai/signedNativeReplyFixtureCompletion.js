// Signed ordinary rehearsal only. The authenticated native host owns the
// retained proof, exact pending attempt, credential, and deterministic port.
import { createNativeConfiguredCompletion } from './nativeConfiguredCompletion.js'

export function createSignedNativeReplyFixtureCompletion({execute,worldId,conversationId,ticket,current}){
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
    readRuntime:async()=> (await bound({type:'readNativeReplyProviderRuntime'})).runtime,
    isCurrent:()=>current()===true,
    transport:async(binding,attemptId,_input,init)=>{
      if(init?.signal?.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})
      const result=await bound({type:'dispatchNativeReplyProviderFixture',attemptId,bindingJson:JSON.stringify(binding)})
      const response=result.exchange
      if(init?.signal?.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})
      if(!response||response.attemptId!==attemptId||typeof response.body!=='string'||response.body.length>4096
        ||!['text/event-stream','application/json'].includes(response.contentType))throw Error('P7_PROVIDER_DISPATCH_REFUSED')
      return new Response(response.body,{status:200,headers:{'content-type':response.contentType}})
    },
  })
}
