import test from 'node:test'
import assert from 'node:assert/strict'
import { createNativeConfiguredCompletion } from '../src/platform/ai/nativeConfiguredCompletion.js'

const dummy=()=>({sessionId:'session-fixture',scopeId:'scope-fixture',authEpoch:1,configurationRevision:1,
  credentialStatus:'saved',endpoint:'https://p7-provider.invalid/v1/',credentialRef:'credential-fixture',model:'fixture-model'})
const json=()=>new Response(JSON.stringify({choices:[{message:{content:'fixture reply'},finish_reason:'stop'}],usage:{prompt_tokens:5,completion_tokens:3}}),{headers:{'content-type':'application/json'}})
function fixture(){
  let runtime=dummy(),alive=true
  const attempts=[],sends=[],dispatch=[]
  const complete=createNativeConfiguredCompletion({readRuntime:()=>({...runtime}),isCurrent:binding=>alive
    &&binding.sessionId===runtime.sessionId&&binding.scopeId===runtime.scopeId&&binding.authEpoch===runtime.authEpoch
    &&binding.configurationRevision===runtime.configurationRevision,
    transport:async(binding,attemptId,url,init)=>{sends.push({binding,attemptId,url,init});return json()}})
  const options={messages:[{role:'user',content:'fixture input'}],stream:false,onAttempt:async a=>attempts.push(a),
    beforeTransport:async()=>{dispatch.push('native proof');return attempts.at(-1).id}}
  return {complete,options,attempts,sends,dispatch,change:patch=>{runtime={...runtime,...patch}},revoke:()=>{alive=false}}
}

test('configured completion sends exact settings only after native pending/dispatch, no redirects or ambient identity',async()=>{
  const f=fixture()
  const result=await f.complete(f.options)
  assert.equal(result.content,'fixture reply')
  assert.deepEqual(f.attempts.map(a=>a.status),['pending','succeeded'])
  assert.deepEqual(f.attempts[1].usage,{promptTokens:5,completionTokens:3,cacheHitTokens:null})
  assert.equal(f.dispatch.length,1);assert.equal(f.sends.length,1)
  const {binding,attemptId,url,init}=f.sends[0]
  assert.equal(attemptId,f.attempts[0].id)
  assert.equal(url,'https://p7-provider.invalid/v1/chat/completions')
  assert.equal(init.headers.has('Authorization'),false)
  assert.equal(binding.credentialRef,'credential-fixture')
  assert.equal(Object.hasOwn(binding,'apiKey'),false)
  assert.equal(JSON.parse(init.body).model,'fixture-model')
  assert.equal(init.redirect,'error');assert.equal(init.credentials,'omit');assert.equal(init.referrerPolicy,'no-referrer')
  assert.equal(init.cache,'no-store')
  assert.equal(JSON.stringify(f.attempts).includes('credential-fixture'),false)
  assert.equal(JSON.stringify(f.attempts).includes('fixture input'),false)
})

test('requires native runtime and ledger/dispatch dependencies; no implicit key, model or fetch',async()=>{
  const f=fixture()
  assert.throws(()=>createNativeConfiguredCompletion({readRuntime:()=>dummy(),isCurrent:()=>true}),/P7_PROVIDER_RUNTIME_UNAVAILABLE/)
  await assert.rejects(f.complete({...f.options,beforeTransport:undefined}),/P7_PROVIDER_RUNTIME_UNAVAILABLE/)
  for(const change of [{credentialStatus:'loading'},{credentialRef:''},{credentialRef:'bad\r\nref'},{apiKey:'should-not-cross-native-boundary'},{model:''},
    {endpoint:'http://p7-provider.invalid'},{endpoint:'https:p7-provider.invalid'},{endpoint:'https://p7-provider.invalid/\n'},{endpoint:'https://example.invalid@p7-provider.invalid'},
    {endpoint:'https://p7-provider.invalid/?secret=fixture'},{endpoint:'https://p7-provider.invalid/#frag'},
    {configurationRevision:0},{authEpoch:0},{sessionId:''}]){
    const g=fixture();g.change(change)
    await assert.rejects(g.complete(g.options),/P7_PROVIDER_RUNTIME_UNAVAILABLE/)
    assert.equal(g.sends.length,0);assert.equal(g.attempts.length,0)
  }
  assert.equal(f.sends.length,0)
})

test('credential changed after ledger pending refuses before dispatch; same revision substitution also fails',async()=>{
  const f=fixture()
  await assert.rejects(f.complete({...f.options,onAttempt:async a=>{f.attempts.push(a);if(a.status==='pending')f.change({credentialRef:'different-fixture'})}}),/P7_PROVIDER_RUNTIME_REVISED/)
  assert.equal(f.sends.length,0);assert.equal(f.dispatch.length,0)
  assert.deepEqual(f.attempts.map(a=>a.status),['pending','failed'])
  assert.equal(f.attempts[1].errorCode,'P7_PROVIDER_RUNTIME_REVISED')
})

test('configuration ABA and native scope switches after native dispatch refuse transport',async()=>{
  for(const patch of [{configurationRevision:3},{authEpoch:2},{scopeId:'other-scope'},{endpoint:'https://another.invalid/v1'}]){
    const f=fixture()
    await assert.rejects(f.complete({...f.options,beforeTransport:async()=>{f.dispatch.push('proof');f.change(patch);return f.attempts.at(-1).id}}),/P7_PROVIDER_RUNTIME_(?:REVOKED|REVISED)/)
    assert.equal(f.sends.length,0);assert.equal(f.dispatch.length,1)
    assert.equal(f.attempts.at(-1).status,'failed')
  }
})

test('revocation after provider terminal accounting preserves ledger but never returns stale content',async()=>{
  const f=fixture()
  await assert.rejects(f.complete({...f.options,onAttempt:async a=>{f.attempts.push(a);if(a.status==='succeeded')f.revoke()}}),/P7_PROVIDER_RUNTIME_REVOKED/)
  assert.equal(f.sends.length,1)
  assert.deepEqual(f.attempts.map(a=>a.status),['pending','succeeded'])
})

test('fallback revalidates the same immutable runtime, never sends to a new provider',async()=>{
  const attempts=[],sends=[],dispatch=[]
  let runtime=dummy()
  const complete=createNativeConfiguredCompletion({readRuntime:()=>({...runtime}),isCurrent:b=>b.configurationRevision===runtime.configurationRevision,
    transport:async(binding,attemptId,url,init)=>{sends.push({binding,attemptId,url,init});return new Response('',{status:415})}})
  await assert.rejects(complete({messages:[{role:'user',content:'fixture'}],onAttempt:async a=>{
    attempts.push(a);if(a.status==='failed'&&attempts.length===2)runtime={...runtime,configurationRevision:2,endpoint:'https://other.invalid/v1'}
  },beforeTransport:async()=>{dispatch.push(true);return attempts.at(-1).id}}),/P7_PROVIDER_RUNTIME_REVOKED/)
  assert.equal(sends.length,1);assert.equal(dispatch.length,1)
  assert.deepEqual(attempts.map(a=>a.status),['pending','failed','pending','failed'])
})

test('root and explicit completion endpoints normalize without a double slash or duplicate version',async()=>{
  for(const [endpoint,wanted] of [
    ['https://p7-provider.invalid/','https://p7-provider.invalid/v1/chat/completions'],
    ['https://p7-provider.invalid/v1','https://p7-provider.invalid/v1/chat/completions'],
    ['https://p7-provider.invalid/chat/completions','https://p7-provider.invalid/chat/completions'],
    ['https://p7-provider.invalid/custom/v1/','https://p7-provider.invalid/custom/v1/chat/completions']
  ]){
    const f=fixture();f.change({endpoint})
    await f.complete(f.options)
    assert.equal(f.sends[0].url,wanted)
  }
})

test('a missing or substituted native dispatch receipt never authorizes transport',async()=>{
  for(const proof of [undefined,'attempt-forged']){
    const f=fixture()
    await assert.rejects(f.complete({...f.options,beforeTransport:async()=>proof}),/P7_PROVIDER_DISPATCH_REFUSED/)
    assert.equal(f.sends.length,0)
    assert.deepEqual(f.attempts.map(a=>a.status),['pending','failed'])
  }
})
