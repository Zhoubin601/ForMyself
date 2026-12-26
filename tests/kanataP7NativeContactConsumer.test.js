import test from 'node:test'
import assert from 'node:assert/strict'
import {createKanataP7NativeContactConsumer} from '../src/application/kanataP7NativeContactConsumer.js'

test('signed contact foreground consumer visits at most one world per tick and never asks for Auth',async()=>{
  const calls=[]
  const consumer=createKanataP7NativeContactConsumer({execute:async(module,command)=>{
    assert.equal(module,'chat');calls.push(command)
    if(command.type==='listWorlds')return {entries:[{id:'world-a',title:'A'},{id:'world-b',title:'B'}]}
    return {worldId:command.worldId,status:command.worldId==='world-a'?'waiting':'completed',resultCount:command.worldId==='world-a'?0:1}
  }})
  assert.equal((await consumer.run({current:()=>true})).status,'waiting')
  assert.equal((await consumer.run({current:()=>true})).status,'completed')
  assert.deepEqual(calls,[{type:'listWorlds'},{type:'runActualOrganizer',kind:'contact',worldId:'world-a'},{type:'runActualOrganizer',kind:'contact',worldId:'world-b'}])
  assert.equal((await consumer.run({current:()=>true})).worldId,'world-a')
  assert.equal(await consumer.run({current:()=>false}),null)
})

test('world page rotates after exact last cursor; lock reset never carries old page',async()=>{
  const calls=[],first=Array.from({length:50},(_,i)=>({id:'world-'+String(i).padStart(2,'0'),title:'fixture'}))
  const consumer=createKanataP7NativeContactConsumer({execute:async(_,command)=>{
    calls.push(command)
    if(command.type==='listWorlds')return command.cursor?{entries:[{id:'world-tail',title:'T'}]}:{entries:first,cursor:'world-49'}
    return {worldId:command.worldId,status:'not-needed',resultCount:0}
  }})
  for(let i=0;i<50;i++)assert.equal((await consumer.run({current:()=>true})).worldId,first[i].id)
  assert.equal((await consumer.run({current:()=>true})).worldId,'world-tail')
  assert.deepEqual(calls.filter(c=>c.type==='listWorlds'),[{type:'listWorlds'},{type:'listWorlds',cursor:'world-49'}])
  consumer.reset();assert.equal((await consumer.run({current:()=>true})).worldId,'world-00')
})

test('foreground lost during scope lookup cannot dispatch; ambiguous write never replays within tick',async()=>{
  let active=true,calls=0
  const consumer=createKanataP7NativeContactConsumer({execute:async(_,command)=>{
    calls++
    if(command.type==='listWorlds'){active=false;return {entries:[{id:'world-a',title:'A'}]}}
    assert.fail('must not dispatch')
  }})
  await assert.rejects(consumer.run({current:()=>active}),/OWNER_CHANGED/)
  assert.equal(calls,1)
  active=true;let writes=0
  const ambiguous=createKanataP7NativeContactConsumer({execute:async(_,command)=>{
    if(command.type==='listWorlds')return {entries:[{id:'world-a',title:'A'}]}
    writes++;throw Error('uncertain')
  }})
  await assert.rejects(ambiguous.run({current:()=>active}),/uncertain/)
  assert.equal(writes,1)
})

test('bad result, scope and forged page cannot be accepted',async()=>{
  for(const page of [{entries:[{id:'bad id'}]},{entries:[{id:'world-a'},{id:'world-a'}]},{entries:[{id:'world-a'}],cursor:'world-a'}]){
    const consumer=createKanataP7NativeContactConsumer({execute:async(_,command)=>{assert.equal(command.type,'listWorlds');return page}})
    await assert.rejects(consumer.run({current:()=>true}),/SCOPE_REFUSED/)
  }
  const consumer=createKanataP7NativeContactConsumer({execute:async(_,command)=>command.type==='listWorlds'?{entries:[{id:'world-a'}]}:{worldId:'other',status:'completed',resultCount:1}})
  await assert.rejects(consumer.run({current:()=>true}),/SCOPE_REFUSED/)
})
