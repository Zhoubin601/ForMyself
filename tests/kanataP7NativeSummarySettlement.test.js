import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { mkdtempSync,rmSync } from 'node:fs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { createKanataSqliteDomains } from '../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { createKanataMessageRepository } from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { m2Fixture,m2FixtureCommands } from './helpers/kanataSqliteM2Fixture.js'
import { settleKanataP7NativeSummary } from '../src/application/kanataP7NativeSummarySettlement.js'

test('native summary settlement preserves originals and prior active memory after malformed/provider failure, retries exact source and reopens',async t=>{
  const dir=mkdtempSync(join(tmpdir(),'p7-summary-')),file=join(dir,'store.db')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  let id=0,now=1800000,live=true,revoke=false
  const tools={id:()=>`p7-summary-${++id}`,clock:()=>now}
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({
        async query(sql,args=[]){return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){const affectedRows=Number(db.prepare(sql).run(...args).changes);if(revoke)live=false;return {affectedRows}},
      })
      db.exec('COMMIT');return result
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=m2Fixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
  const root=fixture.messages[0],worldId=root.worldId,conversationId=root.conversationId
  const instanceId=fixture.instances.find(i=>i.worldId===worldId).id
  const messages=createKanataMessageRepository(operation,tools),domains=createKanataSqliteDomains(operation,tools)
  // New exact source; no inherited sensitive provenance or prior reply.
  const source={...root,id:'p7-summary-source',revision:1,content:'不改变的原始聊天',lifeSources:[],deleted:false}
  delete source.replyToMessageId;delete source.replyToRevision
  await messages.insert(source)
  const refs=[{messageId:source.id,revision:1}]
  await domains.memories.save({id:'p7-summary-prior',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',
    key:'prior-summary',content:'之前有效的摘要',sourceRefs:refs,status:'active',revision:1,visibility:'private',knownBy:[instanceId],conversationId},null)
  const taskId='p7-summary-task'
  await domains.autonomy.enqueue({id:taskId,worldId,conversationId,instanceId,kind:'summary',state:'pending',sourceRefs:refs,
    sourceRevision:1,attempt:0,notBefore:now,leaseUntil:0,idempotencyKey:'p7-summary-exact-source',resultEventIds:[]})
  const assertOwner=()=>{if(!live)throw Error('expired-owner')}
  const snapshot=()=>JSON.stringify(['messages','memories','memory_sources','memory_links'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const initial=snapshot()
  const claim=async()=>{const task=await domains.autonomy.claim(worldId,taskId,now,now+120000);return {worldId,conversationId,instanceId,taskId,attempt:task.attempt,leaseUntil:task.leaseUntil}}
  let pin=await claim()
  const settle=(response,p=pin)=>settleKanataP7NativeSummary({pin:p,response,operation,tools,assertOwner})
  for(const [response,code] of [['{bad','INVALID_MEMORY_RESPONSE'],[null,'MEMORY_GENERATION_FAILED'],['{"summary":" "}','INVALID_MEMORY_CONTENT'],['x'.repeat(64001),'MEMORY_RESPONSE_TOO_LARGE']]){
    assert.deepEqual(await settle(response),{taskId,attempt:pin.attempt,state:'failed',errorCode:code})
    assert.equal(snapshot(),initial)
    const expired=pin;now++;pin=await claim()
    await assert.rejects(settle('{"summary":"迟到结果"}',expired),/P7_SUMMARY_SETTLEMENT_REFUSED/)
  }
  await assert.rejects(settle('{"summary":"跨角色"}',{...pin,instanceId:'not-owner'}),/P7_SUMMARY_SETTLEMENT_REFUSED/)
  revoke=true
  await assert.rejects(settle('{"summary":"有效但已撤权"}'),/expired-owner/)
  revoke=false;live=true;assert.equal(snapshot(),initial)
  assert.equal((await domains.autonomy.taskHeader(worldId,taskId)).state,'running')
  const receipt=await settle('{"summary":"保留原文的新摘要"}')
  assert.equal(receipt.state,'succeeded')
  const result=(await domains.autonomy.taskResults(worldId,taskId,'memories')).ids
  assert.equal(result.length,1)
  db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON')
  assert.equal(db.prepare('SELECT content FROM messages WHERE id=?').get(source.id).content,source.content)
  assert.deepEqual(Object.values(db.prepare('SELECT status,content FROM memories WHERE id=?').get('p7-summary-prior')),['active','之前有效的摘要'])
  assert.deepEqual(Object.values(db.prepare('SELECT status,content,layer FROM memories WHERE id=?').get(result[0])),['active','保留原文的新摘要','L2'])
  assert.equal(db.prepare('SELECT count(*) AS n FROM memory_sources WHERE memory_id=? AND message_id=? AND message_revision=1').get(result[0],source.id).n,1)
})
