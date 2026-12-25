import assert from 'node:assert/strict'
import test from 'node:test'
import { DatabaseSync } from 'node:sqlite'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { m2Fixture, m2FixtureCommands } from './helpers/kanataSqliteM2Fixture.js'
import { createKanataMessageRepository } from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataSqliteDomains } from '../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { readKanataSqliteGroupReplyPlan } from '../src/application/kanataSqliteGroupReplyPlan.js'
import { readKanataSqliteReplyContext } from '../src/application/kanataSqliteReplyContext.js'
import { resolveKanataCharacter } from '../src/features/chat/domain/kanataManagementCore.js'

test('read-only group turn uses existing speaker selector and per-speaker context on real scoped SQLite',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  let readOnly=false
  const operation={async transaction(work){db.exec('BEGIN IMMEDIATE');try{
    const result=await work({
      async query(sql,args=[]){return db.prepare(sql).all(...args)},
      async execute(sql,args=[]){assert.equal(readOnly,false,'read-only plan must not write');return {affectedRows:Number(db.prepare(sql).run(...args).changes)}},
    });db.exec('COMMIT');return result
  }catch(e){db.exec('ROLLBACK');throw e}}}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=m2Fixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
  const group=fixture.conversations.find(c=>c.type==='group'),scope={worldId:group.worldId,conversationId:group.id}
  const world=fixture.worlds.find(w=>w.id===group.worldId),identity=fixture.identities.find(i=>i.worldId===group.worldId)
  const actors=fixture.instances.filter(i=>i.worldId===group.worldId&&group.participantIds.includes(i.id))
  assert.ok(actors.length>=2)
  const chosen=actors.slice(0,2),names=chosen.map(a=>resolveKanataCharacter(fixture,a.id).name)
  const source={id:'group-native-plan-source',...scope,role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content:names.map(name=>'@'+name).join(' ')+' 请发言',createdAt:900000,revision:1,status:'complete',turnId:'group-native-plan-turn',batchId:'group-native-plan-turn'}
  const tools={id:()=>{throw Error('unexpected generated ID')},clock:()=>0}
  const messages=createKanataMessageRepository(operation,tools),domains=createKanataSqliteDomains(operation,tools)
  await messages.insert(source)
  const before=db.prepare('SELECT * FROM messages ORDER BY id').all()
  readOnly=true;let checks=0
  const input={scope,source:{id:source.id,revision:1},conversationRevision:group.revision,messages,domains,assertOwner:()=>{checks++}}
  const plan=await readKanataSqliteGroupReplyPlan(input)
  assert.equal(plan.worldId,world.id);assert.equal(plan.conversationId,group.id);assert.equal(plan.sourceId,source.id)
  assert.equal(plan.maxSpeakers,2);assert.equal(plan.maxMessages,8)
  assert.deepEqual(new Set(plan.speakers),new Set(chosen.map(x=>x.id)));assert.equal(plan.speakers.length,2)
  assert.ok(/^[a-f0-9]{64}$/.test(plan.fingerprint));assert.equal(Object.isFrozen(plan.speakers),true)
  assert.equal((await readKanataSqliteGroupReplyPlan(input)).fingerprint,plan.fingerprint)
  for(const instanceId of plan.speakers){
    const context=await readKanataSqliteReplyContext({...input,instanceId,lifeReaders:{}})
    assert.ok(context.prompt.messages.some(m=>m.role==='user'&&m.content.includes('请发言')))
    assert.ok(context.provenance.history.some(h=>h.id===source.id&&h.revision===1))
  }
  assert.deepEqual(db.prepare('SELECT * FROM messages ORDER BY id').all(),before)
  await assert.rejects(readKanataSqliteGroupReplyPlan({...input,conversationRevision:group.revision+1}))
  await assert.rejects(readKanataSqliteGroupReplyPlan({...input,source:{id:source.id,revision:2}}))
  await assert.rejects(readKanataSqliteGroupReplyPlan({...input,scope:{...scope,worldId:fixture.worlds.find(w=>w.id!==group.worldId).id}}))
  let cut=0;await assert.rejects(readKanataSqliteGroupReplyPlan({...input,assertOwner:()=>{if(++cut===6)throw Error('owner revoked')}}),/owner revoked/)
  assert.ok(checks>20)
  assert.deepEqual(db.prepare('SELECT * FROM messages ORDER BY id').all(),before)
  assert.equal(db.prepare('PRAGMA foreign_key_check').all().length,0)
})
