import test from 'node:test'
import assert from 'node:assert/strict'
import {runKanataP7NativePostReplyOrganizers} from '../src/application/kanataP7NativePostReplyOrganizers.js'
const scope={worldId:'world',conversationId:'conversation',sourceId:'committed-source'}
test('after verified reply native organizer drain uses only committed source and bounds per-actor receipts',async()=>{
  const calls=[],replies=[{status:'completed',summaryCount:1,memoryCount:2,remaining:1},{status:'not-needed',summaryCount:0,memoryCount:0,remaining:0}]
  const outcome=await runKanataP7NativePostReplyOrganizers({scope,current:()=>true,execute:async(module,command)=>{
    assert.equal(module,'chat');calls.push(command);return {...scope,...replies.shift()}
  }})
  assert.deepEqual(outcome,{summaryCount:1,memoryCount:2,failed:0})
  assert.deepEqual(calls,Array(2).fill({type:'runPostReplyOrganizers',...scope}))
})
test('known failed organizer does not replay the already committed reply or repeat same queue entry',async()=>{
  const calls=[],replies=[{status:'failed',summaryCount:1,memoryCount:0,remaining:1},{status:'completed',summaryCount:0,memoryCount:1,remaining:0}]
  assert.deepEqual(await runKanataP7NativePostReplyOrganizers({scope,current:()=>true,execute:async(_,command)=>{calls.push(command);return {...scope,...replies.shift()}}}),{summaryCount:1,memoryCount:1,failed:1})
  assert.equal(calls.length,2);assert(calls.every(c=>c.type==='runPostReplyOrganizers'))
})
test('owner loss, malformed scope, replayed receipt and inflated remaining fail closed with no retry',async()=>{
  let live=true,calls=0
  await assert.rejects(runKanataP7NativePostReplyOrganizers({scope,current:()=>live,execute:async()=>{calls++;live=false;return {...scope,status:'completed',summaryCount:1,memoryCount:1,remaining:1}}}),/OWNER_CHANGED/)
  assert.equal(calls,1)
  for(const bad of [{...scope,worldId:'foreign',remaining:0},{...scope,remaining:8},{...scope,remaining:1}]){
    calls=0
    await assert.rejects(runKanataP7NativePostReplyOrganizers({scope,current:()=>true,execute:async()=>{calls++;return {...bad,status:'completed',summaryCount:1,memoryCount:0}}}),/SCOPE_REFUSED/)
    assert.equal(calls,bad.remaining===1?2:1)
  }
})
