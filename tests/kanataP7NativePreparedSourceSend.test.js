import assert from 'node:assert/strict'
import test from 'node:test'
import { createKanataP7NativeChatSession } from '../src/application/kanataP7NativeChatSession.js'

const state={state:'READY',lease:'synthetic-native',revision:1}
const worldId='world-1',conversationId='conversation-1'
const ids={ticket:'00000000-0000-4000-8000-000000000001',messageId:'00000000-0000-4000-8000-000000000002'}
const ready={worldId,conversationId,...ids}
const prepare={type:'prepareSourceSend',worldId,conversationId,text:'synthetic source'}
const commit={type:'commitSourceSend',worldId,conversationId,ticket:ids.ticket}
const inspect={type:'inspectSourceSend',worldId,conversationId,messageId:ids.messageId}
const ok=data=>({state:'OK',data})
function adapter(execute){return createKanataP7NativeChatSession({async adopt(){return state},execute})}

test('native reservation provides independent exact reconciliation ID before commit; lost commit is never replayed',async()=>{
  const seen=[]
  const session=adapter(async({command})=>{
    seen.push(command)
    if(command.type==='prepareSourceSend')return ok(ready)
    if(command.type==='commitSourceSend')throw Error('lost synthetic receipt')
    return ok({worldId,conversationId,messageId:ids.messageId,status:'present'})
  })
  session.resume();assert.equal(await session.adopt('chat'),true)
  assert.deepEqual(await session.execute('chat',prepare),ready)
  await assert.rejects(session.execute('chat',commit),/SEND_UNCONFIRMED/)
  await assert.rejects(session.execute('chat',commit),/UNAVAILABLE/)
  assert.equal(seen.length,2)
  assert.equal(await session.adopt('chat'),true)
  assert.deepEqual(await session.execute('chat',inspect),{worldId,conversationId,messageId:ids.messageId,status:'present'})
  assert.deepEqual(seen,[prepare,commit,inspect])
})
test('exact commands and receipts refuse renderer source ID, wrong scope and forged status',async()=>{
  const seen=[]
  const session=adapter(async({command})=>{seen.push(command);return ok({...ready,worldId:'other'})})
  session.resume();await session.adopt('chat')
  await assert.rejects(session.execute('chat',{...prepare,messageId:ids.messageId}),/UNAVAILABLE/)
  assert.equal(seen.length,0)
  await assert.rejects(session.execute('chat',prepare),/UNAVAILABLE/)
  assert.equal(seen.length,1)
  await assert.rejects(session.execute('chat',commit),/UNAVAILABLE/)
  assert.equal(seen.length,1)
})
