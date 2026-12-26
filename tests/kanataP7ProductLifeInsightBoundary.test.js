import test from 'node:test'
import assert from 'node:assert/strict'
import {createKanataP7NativeChatSession} from '../src/application/kanataP7NativeChatSession.js'
const ready={state:'READY',lease:'product-life-synthetic',revision:1}
const cmd={type:'runProductLifeInsight',moduleId:'weight'}
test('product insight admits module only, refuses renderer data/credentials and keeps no-provider distinct',async()=>{
  let calls=0
  const adapter=createKanataP7NativeChatSession({
    adopt:async()=>ready,execute:async input=>{calls++;assert.deepEqual(input.command,cmd);return {state:'OK',data:{moduleId:'weight',status:'provider-unavailable'}}},
  })
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  for(const command of [{...cmd,prompt:'forged'},{...cmd,apiKey:'forged'},{...cmd,moduleId:'unknown'}]){
    await assert.rejects(adapter.execute('chat',command),/UNAVAILABLE/)
  }
  assert.equal(calls,0)
  assert.deepEqual(await adapter.execute('chat',cmd),{moduleId:'weight',status:'provider-unavailable'})
  assert.equal(calls,1)
})
test('mismatched module or failed result containing body is refused',async()=>{
  for(const data of [{moduleId:'mood',status:'succeeded',body:'synthetic'},{moduleId:'weight',status:'failed',body:'unexpected'}]){
    const adapter=createKanataP7NativeChatSession({adopt:async()=>ready,execute:async()=>({state:'OK',data})})
    adapter.resume();await adapter.adopt('chat')
    await assert.rejects(adapter.execute('chat',cmd),/UNAVAILABLE/)
  }
})
