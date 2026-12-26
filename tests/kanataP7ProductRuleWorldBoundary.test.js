import test from 'node:test'
import assert from 'node:assert/strict'
import {createKanataP7NativeChatSession} from '../src/application/kanataP7NativeChatSession.js'
const ready={state:'READY',lease:'product-rule',revision:1}
const command={type:'runProductRuleWorld',worldId:'world-1'}
test('rule-only world permits no renderer clock or model and bounds one native window',async()=>{
  let calls=0
  const adapter=createKanataP7NativeChatSession({adopt:async()=>ready,execute:async({command:c})=>{
    calls++;assert.deepEqual(c,command)
    return {state:'OK',data:{worldId:c.worldId,status:'completed',windows:1,ruleEvents:2}}
  }})
  adapter.resume();await adapter.adopt('chat')
  for(const c of [{...command,now:123},{...command,dailyDialogueLimit:0},{...command,model:'fake'}])await assert.rejects(adapter.execute('chat',c),/UNAVAILABLE/)
  assert.equal(calls,0)
  assert.deepEqual(await adapter.execute('chat',command),{worldId:'world-1',status:'completed',windows:1,ruleEvents:2})
  assert.equal(calls,1)
})
