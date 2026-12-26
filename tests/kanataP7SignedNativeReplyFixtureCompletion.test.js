import test from 'node:test'
import assert from 'node:assert/strict'
import { createSignedNativeReplyFixtureCompletion,createProductNativeReplyCompletion } from '../src/platform/ai/signedNativeReplyFixtureCompletion.js'

const runtime={endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'p7-offline-rehearsal',sessionId:'lease',scopeId:'scope',
  authEpoch:3,configurationRevision:5,credentialRef:'opaque',credentialStatus:'saved'}
const scope={worldId:'w',conversationId:'c',ticket:'ticket'}
for(const mode of ['success','revised','revoked','wrong-attempt'])test('signed native configured transport '+mode,async()=>{
  let live=true, pending,dispatch=0, reads=0,settled
  const execute=async(module,command)=>{
    assert.equal(module,'chat');for(const k of Object.keys(scope))assert.equal(command[k],scope[k])
    if(command.type==='readNativeReplyProviderRuntime'){
      reads++
      return {...scope,runtime:mode==='revised'&&reads>=3?{...runtime,configurationRevision:6}:runtime}
    }
    assert.equal(command.type,'dispatchNativeReplyProviderFixture')
    assert.deepEqual(Object.keys(command).sort(),['attemptId','bindingJson','conversationId','ticket','type','worldId'])
    assert.equal(command.attemptId,pending)
    assert.deepEqual(JSON.parse(command.bindingJson),{sessionId:'lease',scopeId:'scope',authEpoch:3,configurationRevision:5,credentialRef:'opaque'})
    dispatch++
    return {...scope,exchange:{attemptId:mode==='wrong-attempt'?'wrong':pending,contentType:'text/event-stream',
      body:'data: '+JSON.stringify({choices:[{delta:{content:'native fixture'},finish_reason:'stop'}],usage:{prompt_tokens:12,completion_tokens:4}})+'\n\ndata: [DONE]\n\n'}}
  }
  const complete=createSignedNativeReplyFixtureCompletion({execute,...scope,current:()=>live})
  const promise=complete({messages:[{role:'user',content:'synthetic'}],signal:new AbortController().signal,
    stream:true,onAttempt:async attempt=>{if(attempt.status==='pending')pending=attempt.id;else settled=attempt.status},
    beforeTransport:async()=>{if(mode==='revoked')live=false;return pending}})
  if(mode==='success'){const result=await promise;assert.deepEqual(result,{content:'native fixture',attemptId:pending});assert.equal(dispatch,1);assert.equal(settled,'succeeded')}
  else{await assert.rejects(promise);assert.equal(dispatch,mode==='wrong-attempt'?1:0);assert.notEqual(settled,'succeeded')}
})

test('product configured transport uses actual response status through the same protocol without forwarding a key or prompt to the bridge',async()=>{
  const configured={...runtime,endpoint:'https://example.test/v1/chat/completions',model:'configured-model'}
  let pending,attempts=[],dispatched=0
  const complete=createProductNativeReplyCompletion({...scope,current:()=>true,execute:async(module,command)=>{
    assert.equal(module,'chat')
    if(command.type==='readConfiguredNativeReplyRuntime')return {...scope,runtime:configured}
    assert.equal(command.type,'dispatchConfiguredNativeReplyProvider')
    assert.deepEqual(Object.keys(command).sort(),['attemptId','bindingJson','conversationId','ticket','type','worldId'])
    assert.equal(command.attemptId,pending);dispatched++
    return {...scope,exchange:{attemptId:pending,status:200,errorCode:'',contentType:'application/json',
      body:JSON.stringify({choices:[{message:{content:'configured reply'},finish_reason:'stop'}],usage:{prompt_tokens:11,completion_tokens:3}})}}
  }})
  const result=await complete({messages:[{role:'user',content:'synthetic'}],stream:false,signal:new AbortController().signal,
    onAttempt:async attempt=>{attempts.push(attempt);if(attempt.status==='pending')pending=attempt.id},beforeTransport:async()=>pending})
  assert.equal(result.content,'configured reply');assert.equal(dispatched,1)
  assert.deepEqual(attempts.map(a=>a.status),['pending','succeeded'])
  assert.ok(attempts[1].usage)
})
