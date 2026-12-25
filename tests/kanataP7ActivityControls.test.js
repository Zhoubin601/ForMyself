import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'
import {runKanataP7NativeActivityControls} from '../src/application/kanataP7NativeActivityControls.js'
import {createKanataAutonomyRepository} from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'

test('P7 bounded actor activity CAS preserves unrelated configuration, cancels only owned contacts and rolls back on denied commit',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  let denied=false,seq=0
  const operation={async transaction(action){db.exec('BEGIN IMMEDIATE');try{
    const result=await action({async query(sql,args=[]){return db.prepare(sql).all(...args)},
      async execute(sql,args=[]){const affectedRows=Number(db.prepare(sql).run(...args).changes);if(denied)throw Error('injected revocation');return {affectedRows}}})
    db.exec('COMMIT');return result
  }catch(e){db.exec('ROLLBACK');throw e}}}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const worldId=fixture.worlds[0].id,otherWorld=fixture.worlds[1].id
  const [actor,otherActor]=fixture.instances.filter(i=>i.worldId===worldId)
  const foreignActor=fixture.instances.find(i=>i.worldId===otherWorld)
  const repo=createKanataAutonomyRepository(operation,{id:()=>`activity-${++seq}`,clock:()=>2000})
  const rows=(table,where='',args=[])=>db.prepare('SELECT * FROM '+table+' '+where+' ORDER BY rowid').all(...args)
  const untouched=()=>JSON.stringify(['autonomy_policies','virtual_schedules','virtual_schedule_days','messages','usage_events','life_grants'].map(t=>rows(t)))
  const sibling=()=>rows('character_instances','WHERE world_id=? AND id=?',[worldId,otherActor.id])
  const foreign=()=>JSON.stringify([rows('worlds','WHERE id=?',[otherWorld]),rows('character_instances','WHERE world_id=?',[otherWorld])])
  const before=await repo.activityControl(worldId,actor.id)
  const untouchedBefore=untouched(),foreignBefore=foreign(),siblingBefore=sibling()
  assert.deepEqual([before.actor.autonomyEnabled,before.actor.proactiveEnabled],[false,false])
  await assert.rejects(repo.activityControl(worldId,foreignActor.id),/AUTONOMY_INSTANCE_SCOPE/)
  await assert.rejects(repo.setActorActivity(worldId,before.world.worldRevision,actor.id,before.actor.revision,{autonomyEnabled:true,proactiveEnabled:false,unexpected:true},2000),/INVALID_ACTIVITY_FLAGS/)
  denied=true
  await assert.rejects(repo.setActorActivity(worldId,before.world.worldRevision,actor.id,before.actor.revision,{autonomyEnabled:true,proactiveEnabled:true},2000),/injected revocation/)
  denied=false;assert.deepEqual(await repo.activityControl(worldId,actor.id),before)
  const enabled=await repo.setActorActivity(worldId,before.world.worldRevision,actor.id,before.actor.revision,{autonomyEnabled:true,proactiveEnabled:true},2000)
  assert.deepEqual(enabled.actor,{id:actor.id,revision:before.actor.revision+1,autonomyEnabled:true,proactiveEnabled:true})
  assert.equal(enabled.world.worldRevision,before.world.worldRevision+1)
  assert.equal(enabled.world.lastSimulatedAt,2000)
  assert.deepEqual([enabled.world.autonomyEnabled,enabled.world.proactiveEnabled,enabled.world.notificationsEnabled],[false,false,false])
  await assert.rejects(repo.setActorActivity(worldId,before.world.worldRevision,actor.id,before.actor.revision,{autonomyEnabled:false,proactiveEnabled:false},3000),/WORLD_ACTIVITY_CONFLICT/)
  assert.deepEqual(await repo.setActorActivity(worldId,enabled.world.worldRevision,actor.id,enabled.actor.revision,{autonomyEnabled:true,proactiveEnabled:true},3000),enabled)
  for(const [id,a] of [['own-contact',actor],['own-running',actor],['sibling-contact',otherActor]]){
    const conversation=fixture.conversations.find(c=>c.worldId===worldId&&c.type==='private'&&c.participantIds.includes(a.id))
    await repo.enqueue({id,worldId,kind:'proactive',state:'pending',idempotencyKey:id,sourceRevision:1,sourceRefs:[],attempt:0,
      notBefore:4000,leaseUntil:0,conversationId:conversation.id,instanceId:a.id,resultEventIds:[]})
  }
  await repo.claim(worldId,'own-running',4000,6000)
  assert.equal(db.prepare("SELECT state FROM background_tasks WHERE id='own-running'").get().state,'running')
  const disabled=await repo.setActorActivity(worldId,enabled.world.worldRevision,actor.id,enabled.actor.revision,{autonomyEnabled:false,proactiveEnabled:false},4000)
  assert.equal(disabled.world.lastSimulatedAt,4000);assert.equal(disabled.actor.revision,enabled.actor.revision+1)
  assert.deepEqual(db.prepare("SELECT id,state,lease_until FROM background_tasks WHERE kind='proactive' ORDER BY id").all().map(r=>({...r})),[
    {id:'own-contact',state:'cancelled',lease_until:0},{id:'own-running',state:'cancelled',lease_until:0},{id:'sibling-contact',state:'pending',lease_until:0}])
  assert.equal(untouched(),untouchedBefore);assert.deepEqual(sibling(),siblingBefore);assert.equal(foreign(),foreignBefore)
  const request={type:'world',worldId,worldRevision:disabled.world.worldRevision,flags:{autonomyEnabled:true,proactiveEnabled:true,notificationsEnabled:false}}
  let owner=true
  const invoke=req=>runKanataP7NativeActivityControls({request:req,operation,assertOwner:()=>{if(!owner)throw Error('owner expired')},now:5000})
  await assert.rejects(invoke({...request,now:123}),/P7_ACTIVITY_CONTROL_REFUSED/)
  owner=false;await assert.rejects(invoke(request),/owner expired/);owner=true
  const worldEnabled=await invoke(request)
  assert.equal(worldEnabled.changed,true)
  assert.deepEqual([worldEnabled.projection.world.autonomyEnabled,worldEnabled.projection.world.proactiveEnabled,worldEnabled.projection.world.notificationsEnabled],[true,true,false])
  assert.equal(worldEnabled.projection.world.lastSimulatedAt,5000)
  await assert.rejects(invoke(request),/P7_ACTIVITY_CONTROL_REFUSED/)
  const actorRequest={type:'actor',worldId,worldRevision:worldEnabled.projection.world.worldRevision,actorId:actor.id,actorRevision:disabled.actor.revision,flags:{autonomyEnabled:true,proactiveEnabled:false}}
  await assert.rejects(invoke({...actorRequest,actorId:foreignActor.id}),/AUTONOMY_INSTANCE_SCOPE/)
  const actorEnabled=await invoke(actorRequest)
  assert.equal(actorEnabled.changed,true)
  assert.equal(actorEnabled.projection.actor.autonomyEnabled,true)
  assert.equal(untouched(),untouchedBefore);assert.deepEqual(sibling(),siblingBefore);assert.equal(foreign(),foreignBefore)
  db.prepare('UPDATE worlds SET archived=1 WHERE id=?').run(otherWorld)
  await assert.rejects(repo.activityControl(otherWorld,foreignActor.id),/WORLD_ACTIVITY_CONFLICT/)
})

import {readFileSync} from 'node:fs'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'
import {activityWorldControl,activityActorControl,changeActorActivityCas,changeActivityWorldRevision,changeWorldActivityCas,cancelActorContact,cancelContact} from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'
import {autonomyQueries,autonomyWrites} from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'
test('Java native activity statements exactly match the audited shared SQLite catalog',()=>{
  const java=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeActivityControl.java','utf8')
  for(const [name,sql,write,arity] of [
    ['WORLD',activityWorldControl,false,1],['ACTOR',activityActorControl,false,2],
    ['ACTOR_CAS',changeActorActivityCas,true,5],['WORLD_BARRIER',changeActivityWorldRevision,true,3],
    ['WORLD_CAS',changeWorldActivityCas,true,6],['CANCEL_ACTOR',cancelActorContact,true,2],['CANCEL_WORLD',cancelContact,true,1]
  ]){
    const expr=java.match(new RegExp('\\b'+name+'\\((.*?),'+write+','+arity+'\\)','s'))?.[1]
    const canonical=expr.match(/"(?:(?:\\.)|[^"\\])*"/g).map(JSON.parse).join('')
    assert.equal(canonical,sql);assert.ok((write?autonomyWrites:autonomyQueries).includes(sql),sha256Text(sql))
  }
  assert.ok(java.includes('OWNER(KanataP7NativeDirectoryEdit.Statement.ATTACH_WORLD_READ.sql,false,1)'))
})
