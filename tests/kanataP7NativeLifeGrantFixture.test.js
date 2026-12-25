import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { mkdtempSync,rmSync,readFileSync } from 'node:fs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { execFileSync } from 'node:child_process'
import { runInNewContext } from 'node:vm'
import { LIFE_GRANT_STATEMENTS } from '../scripts/kanata-native-life-grant-statements.mjs'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { kanataSqliteFixture,kanataFixtureCommands } from './helpers/kanataSqliteFixture.js'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { runKanataP7NativeLifeGrantFixture } from '../src/application/kanataP7NativeLifeGrantFixture.js'

const observations={direct:new Map(),asset:new Map()}
for(const assetMode of [false,true])for(const existing of [true,false])test('life grant and binding actual SQLite '+(existing?'existing grants/bindings':'new grants/bindings')+' '+(assetMode?'exact asset':'direct'),async t=>{
  const observed=observations[assetMode?'asset':'direct']
  const dir=mkdtempSync(join(tmpdir(),'p7-life-grant-')),file=join(dir,'store.db')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  let seq=0,live=true,revoke=false,failCommit=false,trace=false
  const tools={id:()=>`p7-life-grant-${++seq}`,clock:()=>1000}
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({
        async query(sql,args=[]){if(trace)observed.set(sha256Text(sql),'query');return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){if(trace)observed.set(sha256Text(sql),/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write');const affectedRows=Number(db.prepare(sql).run(...args).changes);if(revoke)live=false;return {affectedRows}},
      })
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return result
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  if(!existing){db.exec('DELETE FROM role_bindings; DELETE FROM role_binding_state')}
  const worldId=fixture.worlds[existing?0:1].id,otherWorldId=fixture.worlds[existing?1:0].id
  const [actorA,actorB]=fixture.instances.filter(i=>i.worldId===worldId).map(i=>i.id),otherActor=fixture.instances.find(i=>i.worldId===otherWorldId).id
  const request={stage:'grant',worldId,actorA,actorB,otherWorldId,otherActor,firstMemoryId:'p7-life-first',secondMemoryId:'p7-life-second'}
  const rows=(table,where='',args=[])=>db.prepare('SELECT * FROM '+table+' '+where+' ORDER BY rowid').all(...args)
  const tables=['worlds','character_instances','world_events','world_effects','messages','usage_events','life_grants','memories','memory_life_sources','memory_links','role_binding_state','role_bindings','background_tasks']
  const snap=()=>JSON.stringify(tables.map(table=>rows(table)))
  const unchanged=()=>JSON.stringify(['messages','usage_events','worlds','character_instances','world_events','world_effects','background_tasks'].map(table=>rows(table)))
  const other=()=>JSON.stringify(['life_grants','memories','memory_life_sources','memory_links'].map(table=>rows(table,'WHERE world_id=?',[otherWorldId])))
  const before=snap(),original=unchanged(),otherBefore=other()
  const assertOwner=()=>{if(!live)throw Error('expired-owner')}
  let asset,catalog
  if(assetMode){
    execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
    execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
    asset=readFileSync(join(dir,'kanata-sqlite-native-life-grant.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
    assert.deepEqual(JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-life-grant-statements.json'),'utf8')),LIFE_GRANT_STATEMENTS)
    for(const [id,mode] of Object.entries(LIFE_GRANT_STATEMENTS)){
      assert.equal(catalog[id]?.mode,mode);assert.equal(catalog[id]?.phase,'business')
    }
  }
  async function invoke(request){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('life grant asset timeout')),5000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={mode:'life-grant-fixture',operationKey:'c0e333f2-1c0e-4a24-9294-'+String(++seq).padStart(12,'0'),request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=LIFE_GRANT_STATEMENTS[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length)
            observed.set(req.id,mode)
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute');assert.equal(mode,'write')
            const affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes)
            if(revoke)live=false
            return ok({affectedRows})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        runInNewContext(asset,{window:{P7LifeGrantFixture:bridge},TextEncoder,TextDecoder})
      })
      if(result.op!=='finish')throw Error(result.code)
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return result.receipt
    }catch(e){db.exec('ROLLBACK');throw e}
  }
  const call=async request=>{trace=true;try{return assetMode?await invoke(request):await runKanataP7NativeLifeGrantFixture({request,operation,tools,assertOwner})}finally{trace=false}}
  await assert.rejects(call({...request,otherActor:actorA}),/P7_LIFE_GRANT_REFUSED/)
  await assert.rejects(call({...request,actorA:otherActor,otherActor:actorA}),/KANATA_CONTEXT_SCOPE_DENIED/)
  revoke=true;await assert.rejects(call(request),/expired-owner|P7_LIFE_GRANT_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snap(),before)
  failCommit=true;await assert.rejects(call(request),/injected commit failure/);failCommit=false;assert.equal(snap(),before)
  const admitted=await call(request)
  assert.deepEqual([admitted.read,admitted.remember,admitted.share,admitted.copyId],[true,true,false,null])
  assert.equal(admitted.permissionChecks,true)
  assert.equal(unchanged(),original);assert.equal(other(),otherBefore)
  const mem=id=>db.prepare('SELECT content,status,revision,owner_id FROM memories WHERE id=?').get(id)
  const tag=id=>db.prepare('SELECT grant_id,grant_revision FROM memory_life_sources WHERE memory_id=? ORDER BY grant_id').all(id)
  assert.equal(mem(request.firstMemoryId).status,'active')
  assert.equal(tag(request.firstMemoryId)[0].grant_revision,admitted.grantRevision)
  assert.equal(mem(request.secondMemoryId),undefined)
  const bound=rows('role_bindings')
  assert.deepEqual({...db.prepare("SELECT world_id,instance_id FROM role_bindings WHERE scope='weight'").get()},{world_id:worldId,instance_id:actorA})
  const weight=rows('life_grants',"WHERE world_id=? AND instance_id=? AND module_id='weight'",[worldId,actorA])
  assert.equal(weight.length,1);assert.deepEqual([weight[0].can_read,weight[0].can_remember,weight[0].can_share],[1,0,0])
  const first=snap();db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON');assert.equal(snap(),first)
  const revoked=await call({...request,stage:'revoke'})
  assert.equal(revoked.grantId,admitted.grantId);assert.equal(revoked.grantRevision,admitted.grantRevision+2)
  assert.deepEqual([revoked.read,revoked.remember,revoked.share],[false,true,true])
  assert.equal(revoked.roleRevision,admitted.roleRevision);assert.deepEqual(rows('role_bindings'),bound)
  assert.deepEqual(rows('life_grants',"WHERE world_id=? AND instance_id=? AND module_id='weight'",[worldId,actorA]),weight)
  assert.equal(unchanged(),original);assert.equal(other(),otherBefore)
  for(const [id,rev,owner] of [[request.firstMemoryId,3,actorA],[request.secondMemoryId,2,actorA],[revoked.copyId,2,actorB]]){
    const row=mem(id);assert.deepEqual({...row},{content:'P7 合成生活资料，不读取真实隐私',status:'stale',revision:rev,owner_id:owner})
  }
  assert.equal(tag(request.secondMemoryId)[0].grant_revision,admitted.grantRevision+1)
  assert.equal(tag(revoked.copyId).length,2)
  const revokedState=snap();db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON');assert.equal(snap(),revokedState)
  const oldMemories=JSON.stringify(rows('memories')),oldSources=JSON.stringify(rows('memory_life_sources')),oldLinks=JSON.stringify(rows('memory_links'))
  const additionalRequest={...request,stage:'additional',copyId:revoked.copyId}
  revoke=true;await assert.rejects(call(additionalRequest),/expired-owner|P7_LIFE_GRANT_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snap(),revokedState)
  failCommit=true;await assert.rejects(call(additionalRequest),/injected commit failure/);failCommit=false;assert.equal(snap(),revokedState)
  const additional=await call(additionalRequest)
  assert.equal(additional.roleRevision,revoked.roleRevision+2)
  assert.equal(additional.grantId,revoked.grantId);assert.equal(additional.grantRevision,revoked.grantRevision)
  assert.equal(additional.copyId,revoked.copyId)
  for(const module of ['mood','savings']){
    const binding=db.prepare('SELECT world_id,instance_id FROM role_bindings WHERE scope=?').get(module)
    assert.deepEqual({...binding},{world_id:worldId,instance_id:actorA})
    const grant=rows('life_grants','WHERE world_id=? AND instance_id=? AND module_id=?',[worldId,actorA,module])
    assert.equal(grant.length,1);assert.deepEqual([grant[0].can_read,grant[0].can_remember,grant[0].can_share],[1,0,0])
  }
  assert.equal(JSON.stringify(rows('memories')),oldMemories)
  assert.equal(JSON.stringify(rows('memory_life_sources')),oldSources)
  assert.equal(JSON.stringify(rows('memory_links')),oldLinks)
  assert.equal(unchanged(),original);assert.equal(other(),otherBefore)
  const final=snap();await assert.rejects(call(additionalRequest),/P7_LIFE_GRANT_REFUSED|P7_LIFE_GRANT_NATIVE_REFUSED/);assert.equal(snap(),final)
  db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON');assert.equal(snap(),final)
  const recurringRequest={...request,stage:'recurring',copyId:revoked.copyId}
  revoke=true;await assert.rejects(call(recurringRequest),/expired-owner|P7_LIFE_GRANT_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snap(),final)
  failCommit=true;await assert.rejects(call(recurringRequest),/injected commit failure/);failCommit=false;assert.equal(snap(),final)
  const recurring=await call(recurringRequest)
  assert.equal(recurring.roleRevision,additional.roleRevision+1)
  assert.equal(recurring.grantId,revoked.grantId);assert.equal(recurring.grantRevision,revoked.grantRevision)
  assert.deepEqual({...db.prepare("SELECT world_id,instance_id FROM role_bindings WHERE scope='schedule'").get()},{world_id:worldId,instance_id:actorA})
  const schedule=rows('life_grants',"WHERE world_id=? AND instance_id=? AND module_id='schedule'",[worldId,actorA])
  assert.equal(schedule.length,1);assert.deepEqual([schedule[0].can_read,schedule[0].can_remember,schedule[0].can_share],[1,0,0])
  assert.deepEqual({...db.prepare("SELECT world_id,instance_id FROM role_bindings WHERE scope='todo'").get()},{world_id:worldId,instance_id:actorB})
  assert.equal(JSON.stringify(rows('memories')),oldMemories);assert.equal(JSON.stringify(rows('memory_life_sources')),oldSources)
  assert.equal(JSON.stringify(rows('memory_links')),oldLinks);assert.equal(unchanged(),original);assert.equal(other(),otherBefore)
  const last=snap();await assert.rejects(call(recurringRequest),/P7_LIFE_GRANT_REFUSED|P7_LIFE_GRANT_NATIVE_REFUSED/);assert.equal(snap(),last)
  db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON');assert.equal(snap(),last)
  const aggregateRequest={...request,stage:'aggregate',copyId:revoked.copyId}
  const protectedGrants=()=>JSON.stringify(rows('life_grants',"WHERE NOT((world_id=? AND instance_id=? AND module_id='home') OR (world_id=? AND instance_id=? AND module_id IN ('reports','todo')))",[worldId,actorA,otherWorldId,otherActor]))
  const preserved=protectedGrants(),previousOtherTodo=rows('life_grants',"WHERE world_id=? AND instance_id=? AND module_id='todo'",[otherWorldId,otherActor])
  revoke=true;await assert.rejects(call(aggregateRequest),/expired-owner|P7_LIFE_GRANT_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snap(),last)
  failCommit=true;await assert.rejects(call(aggregateRequest),/injected commit failure/);failCommit=false;assert.equal(snap(),last)
  const aggregate=await call(aggregateRequest)
  assert.equal(aggregate.roleRevision,recurring.roleRevision+1);assert.equal(aggregate.grantId,revoked.grantId);assert.equal(aggregate.grantRevision,revoked.grantRevision)
  assert.deepEqual({...db.prepare("SELECT world_id,instance_id FROM role_bindings WHERE scope='reports'").get()},{world_id:otherWorldId,instance_id:otherActor})
  assert.equal(db.prepare("SELECT world_id FROM role_bindings WHERE scope='home'").get(),undefined)
  for(const [world,actor,module] of [[worldId,actorA,'home'],[otherWorldId,otherActor,'reports'],[otherWorldId,otherActor,'todo']]){
    const grant=rows('life_grants','WHERE world_id=? AND instance_id=? AND module_id=?',[world,actor,module])
    assert.equal(grant.length,1);assert.equal(grant[0].can_read,1)
    if(module!=='todo')assert.deepEqual([grant[0].can_remember,grant[0].can_share],[0,0])
  }
  if(previousOtherTodo[0]?.can_read===1)assert.deepEqual(rows('life_grants',"WHERE world_id=? AND instance_id=? AND module_id='todo'",[otherWorldId,otherActor]),previousOtherTodo)
  assert.equal(protectedGrants(),preserved);assert.equal(JSON.stringify(rows('memories')),oldMemories)
  assert.equal(JSON.stringify(rows('memory_life_sources')),oldSources);assert.equal(JSON.stringify(rows('memory_links')),oldLinks);assert.equal(unchanged(),original)
  const aggregateFinal=snap();await assert.rejects(call(aggregateRequest),/P7_LIFE_GRANT_REFUSED|P7_LIFE_GRANT_NATIVE_REFUSED/);assert.equal(snap(),aggregateFinal)
  db.close();db=new DatabaseSync(file);assert.equal(snap(),aggregateFinal)
})
test('both asset and direct traversals match the fixed SQL modes',()=>{
  for(const observed of Object.values(observations))assert.deepEqual(Object.fromEntries([...observed].sort()),LIFE_GRANT_STATEMENTS)
})
