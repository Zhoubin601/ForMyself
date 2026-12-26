import test from 'node:test'
import assert from 'node:assert/strict'
import {createKanataP7NativeChatSession} from '../src/application/kanataP7NativeChatSession.js'

const receipt={state:'READY',lease:'signed-hint',revision:1}
const hint={status:'pending',worldId:'w',conversationId:'c',messageId:'00000000-0000-4000-8000-000000000001'}
test('new native session can observe only exact pending hint without reading content or renderer authority',async()=>{
  const seen=[]
  const session=createKanataP7NativeChatSession({async adopt(){return receipt},async execute(input){seen.push(input);return {state:'OK',data:hint}}})
  session.resume();assert.equal(await session.adopt('chat'),true)
  await assert.rejects(session.execute('chat',{type:'inspectPendingSourceSend',dataset:'forged'}),/UNAVAILABLE/)
  assert.equal(seen.length,0)
  assert.deepEqual(await session.execute('chat',{type:'inspectPendingSourceSend'}),hint)
  assert.deepEqual(seen[0],{session:receipt,command:{type:'inspectPendingSourceSend'}})
})
test('malformed or forged native journal reply never reveals a hint',async()=>{
  for(const value of [{status:'none',messageId:hint.messageId},{...hint,messageId:'forged'},{...hint,text:'not allowed'}]){
    const session=createKanataP7NativeChatSession({async adopt(){return receipt},async execute(){return {state:'OK',data:value}}})
    session.resume();await session.adopt('chat')
    await assert.rejects(session.execute('chat',{type:'inspectPendingSourceSend'}),/UNAVAILABLE/)
  }
})
