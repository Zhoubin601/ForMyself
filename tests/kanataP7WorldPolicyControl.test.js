import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'
import {readWorldPolicyControl,mutateWorldPolicyControl} from '../src/features/chat/storage/sqlite/kanataWorldPolicyControl.js'

test('P7 policy-only CAS preserves actor flags, schedules and extensions; default policy inserts once or refuses stale changes',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  let denied=false,count=0
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE');try{
      const value=await action({async query(sql,args=[]){return db.prepare(sql).all(...args)},async execute(sql,args=[]){
        const affectedRows=Number(db.prepare(sql).run(...args).changes);if(denied&&++count===2)throw Error('synthetic interruption');return {affectedRows}}})
      db.exec('COMMIT');return value
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const first=fixture.worlds[0].id,second=fixture.worlds[1].id
  const read=worldId=>operation.transaction(tx=>readWorldPolicyControl(tx,worldId))
  const mutate=(worldId,current,fields,now=2000)=>mutateWorldPolicyControl({worldId,worldRevision:current.world.worldRevision,policyRevision:current.policyRevision,fields,operation,now,assertOwner:()=>{}})
  const raw=table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()
  const protectedRows=()=>JSON.stringify(['character_instances','virtual_schedules','virtual_schedule_days','messages','background_tasks','life_grants','usage_events'].map(raw))
  const snapshot=()=>JSON.stringify(['worlds','autonomy_policies'].map(raw))
  const preserved=protectedRows(),original=await read(first),absent=await read(second)
  assert.equal(original.persisted,true);assert.equal(absent.persisted,false);assert.equal(absent.policyRevision,1)
  assert.deepEqual(absent.fields,{dailyDialogueLimit:0,maxCatchUpHours:3,freedom:'strict',quietStartMinute:1320,quietEndMinute:480,socialChannel:'private'})
  const fields={dailyDialogueLimit:3,maxCatchUpHours:6,freedom:'standard',quietStartMinute:1300,quietEndMinute:420,socialChannel:'group'}
  const initial=snapshot()
  await assert.rejects(mutate(first,original,{...fields,dailyDialogueLimit:5}),/INVALID_AUTONOMY_POLICY/)
  await assert.rejects(mutate(first,original,{...fields,notificationsEnabled:true}),/INVALID_AUTONOMY_POLICY/)
  denied=true;await assert.rejects(mutate(first,original,fields),/synthetic interruption/);denied=false
  assert.equal(snapshot(),initial)
  db.prepare('UPDATE autonomy_policies SET extensions_json=? WHERE world_id=?').run('{"syntheticExtension":true}',first)
  const edited=await mutate(first,original,fields)
  assert.equal(edited.changed,true);assert.equal(edited.projection.policyRevision,original.policyRevision+1)
  assert.deepEqual(edited.projection.fields,fields);assert.equal(edited.projection.world.worldRevision,original.world.worldRevision+1)
  assert.equal(edited.projection.world.lastSimulatedAt,2000)
  assert.equal(db.prepare('SELECT extensions_json AS e FROM autonomy_policies WHERE world_id=?').get(first).e,'{"syntheticExtension":true}')
  await assert.rejects(mutate(first,original,fields),/WORLD_ACTIVITY_CONFLICT/)
  const beforeNoop=snapshot()
  assert.equal((await mutate(first,edited.projection,fields,3000)).changed,false);assert.equal(snapshot(),beforeNoop)
  assert.deepEqual(await read(second),absent)
  assert.equal((await mutate(second,absent,absent.fields)).changed,false);assert.equal((await read(second)).persisted,false)
  const created=await mutate(second,absent,{...fields,dailyDialogueLimit:1},4000)
  assert.equal(created.projection.persisted,true);assert.equal(created.projection.policyRevision,2)
  assert.equal(created.projection.world.lastSimulatedAt,4000)
  assert.equal(protectedRows(),preserved)
  assert.deepEqual(await read(first),edited.projection)
})

import {readFileSync} from 'node:fs'
import {worldPolicyRead,worldPolicyInsert,worldPolicyUpdate,worldPolicyControlQueries,worldPolicyControlWrites} from '../src/features/chat/storage/sqlite/kanataWorldPolicyControl.js'
test('signed Java policy statements match shared SQLite exact catalog',()=>{
  const java=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeWorldPolicy.java','utf8')
  for(const [name,sql,write,arity] of [['READ',worldPolicyRead,false,1],['INSERT',worldPolicyInsert,true,9],['UPDATE',worldPolicyUpdate,true,8]]){
    const expr=java.match(new RegExp('\\b'+name+'\\((.*?),'+write+','+arity+'\\)','s'))?.[1]
    assert.equal(expr.match(/"(?:(?:\\.)|[^"\\])*"/g).map(JSON.parse).join(''),sql)
    assert.ok((write?worldPolicyControlWrites:worldPolicyControlQueries).includes(sql))
  }
})
