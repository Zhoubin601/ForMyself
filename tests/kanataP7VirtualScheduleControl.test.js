import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'
import {mutateVirtualScheduleControl,readVirtualScheduleControlPage} from '../src/features/chat/storage/sqlite/kanataVirtualScheduleControl.js'
import {createKanataAutonomyRepository,busyActor} from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'

test('P7 exact per-actor virtual schedule create/edit/delete preserves sibling policy/state, refuses overlap and rolls back partial days',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  let failWrite=0,writes=0,seq=0,now=2000,live=true
  const operation={async transaction(action){db.exec('BEGIN IMMEDIATE');try{
    const value=await action({async query(sql,args=[]){return db.prepare(sql).all(...args)},async execute(sql,args=[]){
      const affectedRows=Number(db.prepare(sql).run(...args).changes)
      if(++writes===failWrite)throw Error('synthetic interruption')
      return {affectedRows}
    }})
    db.exec('COMMIT');return value
  }catch(e){db.exec('ROLLBACK');throw e}}}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const worldId=fixture.worlds[0].id,actorId=fixture.virtualSchedules[0].instanceId
  const otherId=fixture.instances.find(i=>i.worldId===worldId&&i.id!==actorId).id
  const foreign=fixture.instances.find(i=>i.worldId!==worldId)
  const activity=createKanataAutonomyRepository(operation,{id:()=>`test-${++seq}`,clock:()=>now})
  const invoke=request=>mutateVirtualScheduleControl({request,operation,clock:()=>now,id:()=>`schedule-new-${++seq}`,assertOwner:()=>{if(!live)throw Error('expired')}})
  const list=(id=actorId)=>operation.transaction(tx=>readVirtualScheduleControlPage(tx,worldId,id))
  const raw=(table)=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()
  const snapshot=()=>JSON.stringify(['worlds','character_instances','virtual_schedules','virtual_schedule_days','entity_ids','autonomy_policies','messages','background_tasks','usage_events'].map(raw))
  const unchanged=()=>JSON.stringify(['character_instances','autonomy_policies','messages','background_tasks','usage_events'].map(raw))
  const initial=await list(),before=snapshot(),otherBefore=unchanged(),actorBefore=(await activity.activityControl(worldId,actorId)).actor
  assert.equal(initial.entries.length,1);assert.deepEqual(initial.entries[0],{id:'schedule-one',revision:1,startMinute:600,endMinute:660,daysMask:5,location:'合成地点',activity:'合成活动',resting:false})
  const fields={daysMask:5,startMinute:660,endMinute:720,location:'合成地点二',activity:'合成活动二',resting:true}
  const create={type:'create',worldId,actorId,worldRevision:initial.worldRevision,fields}
  await assert.rejects(invoke({...create,fields:{...fields,startMinute:650}}),/VIRTUAL_SCHEDULE_CONFLICT/)
  await assert.rejects(invoke({...create,fields:{...fields,daysMask:0}}),/INVALID_VIRTUAL_SCHEDULE_FIELDS/)
  await assert.rejects(invoke({...create,actorId:foreign.id}),/AUTONOMY_INSTANCE_SCOPE/)
  live=false;await assert.rejects(invoke(create),/expired/);live=true
  failWrite=writes+2;await assert.rejects(invoke(create),/synthetic interruption/);failWrite=0
  assert.equal(snapshot(),before)
  const created=await invoke(create)
  assert.equal(created.worldRevision,initial.worldRevision+1);assert.deepEqual(created.item,{id:created.item.id,revision:1,...fields})
  assert.equal((await list()).entries.length,2);assert.equal((await list(otherId)).entries.length,0)
  assert.deepEqual((await activity.activityControl(worldId,actorId)).actor,actorBefore)
  await assert.rejects(invoke(create),/WORLD_ACTIVITY_CONFLICT/)
  const editedFields={...fields,daysMask:2,startMinute:630,endMinute:700,resting:false}
  const edit={type:'edit',worldId,actorId,worldRevision:created.worldRevision,scheduleId:created.item.id,scheduleRevision:1,fields:editedFields}
  await assert.rejects(invoke({...edit,actorId:otherId}),/VIRTUAL_SCHEDULE_SCOPE/)
  await assert.rejects(invoke({...edit,fields:{...editedFields,daysMask:1}}),/VIRTUAL_SCHEDULE_CONFLICT/)
  now=3000
  db.prepare('UPDATE virtual_schedules SET extensions_json=? WHERE world_id=? AND id=?').run('{"syntheticExtension":true}',worldId,created.item.id)
  const edited=await invoke(edit)
  assert.deepEqual(edited.item,{id:created.item.id,revision:2,...editedFields})
  assert.equal(db.prepare('SELECT extensions_json AS e FROM virtual_schedules WHERE id=?').get(created.item.id).e,'{"syntheticExtension":true}')
  assert.equal((await activity.activityControl(worldId)).world.lastSimulatedAt,3000)
  const editedSnapshot=snapshot()
  assert.equal((await invoke({...edit,worldRevision:edited.worldRevision,scheduleRevision:2})).changed,false)
  assert.equal(snapshot(),editedSnapshot)
  const del={type:'delete',worldId,actorId,worldRevision:edited.worldRevision,scheduleId:created.item.id,scheduleRevision:2}
  failWrite=writes+2;await assert.rejects(invoke(del),/synthetic interruption/);failWrite=0
  assert.equal(snapshot(),editedSnapshot)
  const deleted=await invoke(del)
  assert.equal(deleted.deletedId,created.item.id);assert.equal(deleted.worldRevision,edited.worldRevision+1)
  assert.equal(db.prepare('SELECT count(*) AS n FROM entity_ids WHERE id=?').get(created.item.id).n,0)
  assert.deepEqual((await list()).entries,initial.entries)
  assert.equal(unchanged(),otherBefore);assert.equal((await list(otherId)).entries.length,0)
  // The exact virtual schedule rows now feed the existing native busy-actor
  // query; an enabled actor is busy only within its own matching day/interval.
  const current=await activity.activityControl(worldId,actorId)
  const enabled=await activity.setActorActivity(worldId,current.world.worldRevision,actorId,current.actor.revision,{autonomyEnabled:true,proactiveEnabled:false},4000)
  const waitFields={daysMask:2,startMinute:100,endMinute:200,location:'synthetic',activity:'synthetic',resting:false}
  await invoke({type:'create',worldId,actorId,worldRevision:enabled.world.worldRevision,fields:waitFields})
  assert.equal(db.prepare(busyActor).all(worldId,actorId,2,150,150).length,1)
  assert.equal(db.prepare(busyActor).all(worldId,actorId,3,150,150).length,0)
  assert.equal(db.prepare(busyActor).all(worldId,otherId,2,150,150).length,0)

})

import {readFileSync} from 'node:fs'
import {virtualScheduleControlQueries,virtualScheduleControlWrites,scheduleControlList,scheduleControlOne,scheduleControlDays,scheduleControlCount,scheduleControlOverlap,scheduleControlInsert,scheduleControlUpdate,scheduleControlClearDays,scheduleControlAddDay,scheduleControlDelete} from '../src/features/chat/storage/sqlite/kanataVirtualScheduleControl.js'
test('native virtual schedule statements exactly match bounded shared SQLite statements',()=>{
  const java=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeVirtualSchedule.java','utf8')
  for(const [name,sql,write,arity] of [
    ['LIST',scheduleControlList,false,4],['ONE',scheduleControlOne,false,3],['DAYS',scheduleControlDays,false,2],
    ['COUNT',scheduleControlCount,false,1],['OVERLAP',scheduleControlOverlap,false,6],['INSERT',scheduleControlInsert,true,10],
    ['UPDATE',scheduleControlUpdate,true,9],['CLEAR_DAYS',scheduleControlClearDays,true,2],['ADD_DAY',scheduleControlAddDay,true,3],['DELETE',scheduleControlDelete,true,4]
  ]){
    const expr=java.match(new RegExp('\\b'+name+'\\((.*?),'+write+','+arity+'\\)','s'))?.[1]
    assert.equal(expr.match(/"(?:(?:\\.)|[^"\\])*"/g).map(JSON.parse).join(''),sql)
    assert.ok((write?virtualScheduleControlWrites:virtualScheduleControlQueries).includes(sql))
  }
})
