import test from 'node:test'
import assert from 'node:assert/strict'
import {createKanataP7NativeSocialConsumer} from '../src/application/kanataP7NativeSocialConsumer.js'
test('signed social foreground shares world cursor and trusts native rule-only or social outcome',async()=>{
  const calls=[]
  const c=createKanataP7NativeSocialConsumer({execute:async(_,command)=>{
    calls.push(command)
    if(command.type==='listWorlds')return {entries:[{id:'a'},{id:'b'},{id:'c'}]}
    return command.worldId==='a'?{worldId:'a',status:'not-needed',windows:0,ruleEvents:0,socialScenes:0}
      :command.worldId==='b'?{worldId:'b',status:'completed',windows:1,ruleEvents:2,socialScenes:0}
      :{worldId:'c',status:'completed',windows:1,ruleEvents:2,socialScenes:1}
  }})
  assert.equal((await c.run({current:()=>true})).socialScenes,0)
  assert.equal((await c.run({current:()=>true})).ruleEvents,2)
  assert.equal((await c.run({current:()=>true})).socialScenes,1)
  assert.deepEqual(calls,[{type:'listWorlds'},...['a','b','c'].map(worldId=>({type:'runActualSocialWorld',worldId}))])
})
test('social malformed or forged native result and lifecycle loss fail closed without replay',async()=>{
  for(const receipt of [{worldId:'foreign',status:'completed',windows:1,ruleEvents:0,socialScenes:1},
    {worldId:'a',status:'not-needed',windows:0,ruleEvents:1,socialScenes:0},{worldId:'a',status:'completed',windows:2,ruleEvents:0,socialScenes:1},
    {worldId:'a',status:'completed',windows:0,ruleEvents:0,socialScenes:0},{worldId:'a',status:'completed',windows:0,ruleEvents:0,socialScenes:1},{worldId:'a',status:'not-needed',windows:0,ruleEvents:0,socialScenes:1}]){
    let count=0
    const c=createKanataP7NativeSocialConsumer({execute:async(_,command)=>{
      if(command.type==='listWorlds')return {entries:[{id:'a'}]}
      count++;return receipt
    }})
    await assert.rejects(c.run({current:()=>true}),/SCOPE_REFUSED/);assert.equal(count,1)
  }
  let live=true,writes=0
  const c=createKanataP7NativeSocialConsumer({execute:async(_,command)=>{
    if(command.type==='listWorlds'){live=false;return {entries:[{id:'a'}]}}
    writes++;throw Error('must not execute')
  }})
  await assert.rejects(c.run({current:()=>live}),/OWNER_CHANGED/);assert.equal(writes,0)
})
