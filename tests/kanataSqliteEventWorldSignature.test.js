import assert from 'node:assert/strict'
import test from 'node:test'
import { eventPlanDdl } from '../src/features/chat/storage/sqlite/kanataEventPlanOrder.js'
import { eventRevocationQueries } from '../src/features/chat/storage/sqlite/kanataEventRevocation.js'
import { eventWorldSignature } from '../src/features/chat/storage/sqlite/kanataEventWorldSignature.js'
import { eventCompatFixture } from './helpers/kanataEventCompatFixture.js'

test('E full-world signature detects unrelated Events, Effects, Baselines and normalized links', async t => {
  const h=await eventCompatFixture();t.after(h.close)
  const root=await h.domains.events.proposeAcknowledged(h.fields,'signature-root')
  const original=await eventWorldSignature(h.tx,h.worldId)
  const changes=[
    ["UPDATE world_events SET summary=summary||'x' WHERE id='event-independent'",[]],
    ["UPDATE world_events SET extensions_json=json_set(extensions_json,'$.future',json('{\"kept\":true}')) WHERE id='event-independent'",[]],
    ["UPDATE world_effects SET value_json=json_quote('changed') WHERE id='effect-independent'",[]],
    ["UPDATE world_effects SET extensions_json=json_set(extensions_json,'$.future',2) WHERE id='effect-independent'",[]],
    ["UPDATE effect_baselines SET value_json=json_quote('changed') WHERE id='baseline-one'",[]],
    ["UPDATE effect_baselines SET extensions_json=json_set(extensions_json,'$.future',2) WHERE id='baseline-one'",[]],
    ['INSERT INTO event_causes(world_id,event_id,cause_event_id) VALUES(?,?,?)',[h.worldId,root.id,'event-independent']],
  ]
  for(const [sql,args] of changes){
    let changed
    await assert.rejects(h.operation.transaction(async tx=>{
      await tx.execute(sql,args);changed=await eventWorldSignature(tx,h.worldId)
      throw Error('ROLL_BACK_SYNTHETIC_CHANGE')
    }),/ROLL_BACK_SYNTHETIC_CHANGE/)
    assert.notEqual(changed,original,sql)
    assert.equal(await eventWorldSignature(h.tx,h.worldId),original)
  }
  h.db.prepare('UPDATE world_events SET rowid=(SELECT max(rowid)+1 FROM world_events) WHERE id=?').run(root.id)
  assert.equal(await eventWorldSignature(h.tx,h.worldId),original)
  const other=h.fixture.worlds.find(w=>w.id!==h.worldId)
  await h.domains.events.proposeAcknowledged({...h.fields,worldId:other.id,participantIds:[h.fixture.instances.find(i=>i.worldId===other.id).id]},'other-world-signature')
  assert.equal(await eventWorldSignature(h.tx,h.worldId),original)
})

test('E full-world signature streams oversized Unicode extensions and releases cancelled work', async t => {
  const h=await eventCompatFixture();t.after(h.close)
  h.db.prepare("UPDATE world_events SET extensions_json=json_set(extensions_json,'$.future',?) WHERE id='event-independent'")
    .run('界😀\ud800'.repeat(10000))
  let maxRows=0,maxPart=0,chunked=0,largeInline=0
  const tx={...h.tx,async query(sql,args){
    const rows=await h.tx.query(sql,args);maxRows=Math.max(maxRows,rows.length)
    for(const row of rows){
      if(Object.hasOwn(row,'item')&&row.item!==null)largeInline+=Array.from(String(row.item)).length>4096?1:0
      if(Object.hasOwn(row,'part')){maxPart=Math.max(maxPart,Array.from(row.part).length);chunked++}
    }
    return rows
  }}
  const first=await eventWorldSignature(tx,h.worldId)
  assert.equal(await eventWorldSignature(tx,h.worldId),first)
  assert(maxRows<=50&&maxPart<=4096&&chunked>1&&largeInline===0)
  let queries=0
  await assert.rejects(eventWorldSignature({...h.tx,query:async(sql,args)=>{
    if(++queries===3)throw Error('CANCELLED_SIGNATURE')
    return h.tx.query(sql,args)
  }},h.worldId),/CANCELLED_SIGNATURE/)
  assert.equal(queries,3)
  assert.equal(await eventWorldSignature(h.tx,h.worldId),first)
})

test('E compact confirmation retains revoked descendants without repeating their revision or audit', async t => {
  const h=await eventCompatFixture();t.after(h.close)
  const e=h.domains.events
  const root=await e.proposeAcknowledged(h.fields,'no-op-root')
  await e.commitAcknowledged(h.worldId,root.id,1)
  const child=await e.proposeAcknowledged({...h.fields,causedByEventIds:[root.id]},'no-op-child')
  await e.commitAcknowledged(h.worldId,child.id,1)
  await e.confirmRevocation((await e.openRevocation(h.worldId,child.id)).plan,undefined,'child-first')
  const before=h.db.prepare('SELECT revision FROM world_events WHERE id=?').get(child.id).revision
  const audits=h.db.prepare('SELECT count(*) AS n FROM event_audits WHERE event_id=?').get(child.id).n
  const page=await e.openRevocation(h.worldId,root.id)
  assert.equal(page.plan.revokeCount,2)
  assert.deepEqual(page.entries.map(row=>row.id),[root.id,child.id])
  await e.confirmRevocation(page.plan,undefined,'root-second')
  assert.equal(h.db.prepare('SELECT revision FROM world_events WHERE id=?').get(child.id).revision,before)
  assert.equal(h.db.prepare('SELECT count(*) AS n FROM event_audits WHERE event_id=?').get(child.id).n,audits)
})

test('E compact preview becomes stale after an unrelated event without applying old confirmation', async t => {
  const h=await eventCompatFixture();t.after(h.close)
  const e=h.domains.events
  const root=await e.proposeAcknowledged(h.fields,'unrelated-root')
  const page=await e.openRevocation(h.worldId,root.id)
  await e.proposeAcknowledged({...h.fields,summary:'unrelated'},'unrelated-new')
  await assert.rejects(e.confirmRevocation(page.plan,undefined,'old-plan'),/EVENT_REVOKE_PREVIEW_STALE/)
  assert.equal((await e.managedEvent(h.worldId,root.id)).status,'candidate')
})

test('event confirmation binds actual current memory and relationship impacts, including a newly linked memory',async t=>{
  const h=await eventCompatFixture();t.after(h.close)
  const e=h.domains.events
  const rel=h.db.prepare('SELECT id,from_id,to_id FROM relationships WHERE world_id=? AND from_id=? LIMIT 1').get(h.worldId,h.instanceId)
  assert.ok(rel)
  const support={...h.fields,kind:'support',action:{relationshipId:rel.id},participantIds:[rel.from_id,rel.to_id]}
  const root=await e.proposeAcknowledged(support,'impact-root');await e.commitAcknowledged(h.worldId,root.id,1)
  const child=await e.proposeAcknowledged({...support,causality:'unknown'},'impact-uncertain');await e.commitAcknowledged(h.worldId,child.id,1)
  const otherRel=h.db.prepare('SELECT id,from_id,to_id FROM relationships WHERE world_id=? AND from_id=? AND id<>? LIMIT 1').get(h.worldId,h.instanceId,rel.id)
  assert.ok(otherRel)
  const extra=await e.proposeAcknowledged({...support,causality:'unknown',action:{relationshipId:otherRel.id},participantIds:[otherRel.from_id,otherRel.to_id]},'impact-extra-relationship')
  await e.commitAcknowledged(h.worldId,extra.id,1)
  const otherRelationshipBefore=h.db.prepare('SELECT * FROM relationships WHERE world_id=? AND id=?').get(h.worldId,otherRel.id)
  const add=h.db.prepare("INSERT INTO memories(id,world_id,owner_type,owner_id,owner_instance_id,layer,memory_key,content,status,revision,visibility) VALUES(?,?,'character',?,?,'L3','synthetic','synthetic','active',1,'private')")
  const link=h.db.prepare('INSERT INTO memory_events(world_id,memory_id,event_id) VALUES(?,?,?)')
  const insert=(id,event)=>{add.run(id,h.worldId,h.instanceId,h.instanceId);link.run(h.worldId,id,event)}
  for(let i=0;i<130;i++)insert('impact-memory-'+String(i).padStart(3,'0'),root.id)
  insert('impact-uncertain-memory',child.id)
  link.run(h.worldId,'impact-memory-000',child.id)
  insert('impact-deleted',root.id);h.db.prepare("UPDATE memories SET status='deleted' WHERE id='impact-deleted'").run()
  let maxRows=0,batches=0
  const originalQuery=h.tx.query
  h.tx.query=async(sql,args)=>{
    const rows=await originalQuery(sql,args)
    if(eventRevocationQueries.slice(-2).includes(sql)){maxRows=Math.max(maxRows,rows.length);batches++}
    return rows
  }
  const first=await e.openRevocation(h.worldId,root.id)
  assert.ok(batches>=3&&maxRows===128)
  h.tx.query=originalQuery
  for(const ddl of eventPlanDdl)h.db.exec(ddl)
  for(const query of eventRevocationQueries.slice(-2)){
    const plan=h.db.prepare('EXPLAIN QUERY PLAN '+query).all(h.worldId,'').map(row=>row.detail)
    assert.ok(!plan.some(detail=>detail.includes('TEMP B-TREE')),plan.join('; '))
    assert.ok(plan.some(detail=>detail.includes('memory_id>?')||detail.includes('target_id>?')),plan.join('; '))
  }
  assert.deepEqual(first.plan.impact,{revokeMemories:130,additionalReviewMemories:1,revokeRelationships:1,additionalReviewRelationships:1})
  insert('impact-late',root.id)
  await assert.rejects(e.confirmRevocation(first.plan,'keep-independent','impact-stale-memory'),/EVENT_REVOKE_PREVIEW_STALE/)
  assert.equal(h.db.prepare('SELECT status FROM memories WHERE id=?').get('impact-late').status,'active')
  assert.equal((await e.managedEvent(h.worldId,root.id)).status,'committed')
  const second=await e.openRevocation(h.worldId,root.id)
  assert.equal(second.plan.impact.revokeMemories,131)
  h.db.prepare('UPDATE relationships SET revision=revision+1 WHERE world_id=? AND id=?').run(h.worldId,rel.id)
  await assert.rejects(e.confirmRevocation(second.plan,'keep-independent','impact-stale-relationship'),/EVENT_REVOKE_PREVIEW_STALE/)
  const third=await e.openRevocation(h.worldId,root.id)
  const receipt=await e.confirmRevocation(third.plan,'keep-independent','impact-fresh')
  assert.deepEqual(receipt,{revoked:third.plan.revokeCount,needsReview:0})
  assert.equal(h.db.prepare("SELECT count(*) AS n FROM memories WHERE id LIKE 'impact-%' AND status='stale'").get().n,131)
  assert.equal(h.db.prepare('SELECT status FROM memories WHERE id=?').get('impact-uncertain-memory').status,'active')
  assert.equal(h.db.prepare('SELECT status FROM memories WHERE id=?').get('impact-deleted').status,'deleted')
  assert.deepEqual(h.db.prepare('SELECT * FROM relationships WHERE world_id=? AND id=?').get(h.worldId,otherRel.id),otherRelationshipBefore)
})
