import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {mkdtempSync,rmSync,readFileSync} from 'node:fs'
import {join} from 'node:path'
import {execFileSync} from 'node:child_process'
import {runInNewContext} from 'node:vm'
import {WORLD_ISOLATION_STATEMENTS} from '../scripts/kanata-native-world-isolation-statements.mjs'
import {tmpdir} from 'node:os'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'
import {runKanataP7NativeWorldIsolationFixture} from '../src/application/kanataP7NativeWorldIsolationFixture.js'

const observations={direct:new Map(),asset:new Map()}
for(const assetMode of [false,true])for(const existing of [true,false])test('two actual copies of the same role card keep memory and relationship effects independent across cold reopen and source deletion existing relationship '+existing+' '+(assetMode?'asset':'direct'),async t=>{
  const observed=observations[assetMode?'asset':'direct']
  const dir=mkdtempSync(join(tmpdir(),'p7-world-isolation-')),file=join(dir,'db.sqlite')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  let seq=0,live=true,revoke=false,readOnly=false,failCommit=false,trace=false
  const tools={id:()=>`p7-world-isolate-${++seq}`,clock:()=>1800000}
  const operation={async transaction(action){db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({async query(sql,args=[]){if(trace)observed.set(sha256Text(sql),'query');return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){assert(!readOnly,'read phases must not write');if(trace)observed.set(sha256Text(sql),/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write');const affectedRows=Number(db.prepare(sql).run(...args).changes);if(revoke)live=false;return{affectedRows}}})
      if(failCommit)throw Error('test-commit-failed')
      db.exec('COMMIT');return result
    }catch(error){db.exec('ROLLBACK');throw error}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const first=fixture.instances[0]
  const other=fixture.instances.find(i=>i.worldId!==first.worldId&&i.cardId===first.cardId&&i.cardVersionId===first.cardVersionId)
  assert(other)
  const scope=actor=>({worldId:actor.worldId,instanceId:actor.id,
    conversationId:fixture.conversations.find(c=>c.worldId===actor.worldId&&c.type==='private'&&c.participantIds.includes(actor.id)).id})
  if(!existing)for(const actor of [first,other])db.prepare('DELETE FROM relationships WHERE world_id=? AND from_id=? AND to_id=?').run(actor.worldId,actor.id,fixture.identities.find(i=>i.worldId===actor.worldId).id)
  const a=scope(first),b=scope(other),request={stage:'seed',a,b}
  const tables=['world_events','event_sources','event_participants','memories','memory_sources','memory_known_by','relationships','relationship_events','world_effects','effect_baselines','messages','character_instances']
  // Every B-world source, event, relationship, memory, effect and actor row
  // must stay byte-identical if A's source is deleted.
  const snapshot=(worldId)=>JSON.stringify(tables.map(name=>db.prepare('SELECT * FROM '+name+(worldId?' WHERE world_id=?':'')+' ORDER BY rowid').all(...(worldId?[worldId]:[]))))
  const before=snapshot()
  const assertOwner=()=>{if(!live)throw Error('owner-revoked')}
  let asset,catalog
  if(assetMode){
    execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
    execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
    asset=readFileSync(join(dir,'kanata-sqlite-native-world-isolation.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
    assert.deepEqual(JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-world-isolation-statements.json'),'utf8')),WORLD_ISOLATION_STATEMENTS)
    for(const [id,mode] of Object.entries(WORLD_ISOLATION_STATEMENTS)){assert.equal(catalog[id]?.mode,mode);assert.equal(catalog[id]?.phase,'business')}
  }
  async function invoke(request){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('isolation asset timeout')),10000)
        const scope={mode:'world-isolation-fixture',now:tools.clock(),operationKey:'c0e333f2-1c0e-4a24-9294-'+String(++seq).padStart(12,'0'),request}
        const ok=value=>JSON.stringify({ok:true,value})
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=WORLD_ISOLATION_STATEMENTS[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length);observed.set(req.id,mode)
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute');assert(!readOnly,'cold phase must not write')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(mode,'write')
            const affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes);if(revoke)live=false;return ok({affectedRows})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        runInNewContext(asset,{window:{P7WorldIsolationFixture:bridge},TextEncoder,TextDecoder})
      })
      if(result.op!=='finish')throw Error(result.code)
      if(failCommit)throw Error('test-commit-failed')
      db.exec('COMMIT');return result.receipt
    }catch(error){db.exec('ROLLBACK');throw error}
  }
  const call=async req=>{trace=true;readOnly=req.stage==='read'||req.stage==='deleted-read';try{return assetMode?await invoke(req):await runKanataP7NativeWorldIsolationFixture({request:req,operation,tools,assertOwner})}finally{trace=false;readOnly=false}}
  await assert.rejects(call({...request,b:{...b,instanceId:a.instanceId}}),/WORLD_ISOLATION_REFUSED/)
  revoke=true;await assert.rejects(call(request),/owner-revoked|P7_WORLD_ISOLATION_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snapshot(),before)
  failCommit=true;await assert.rejects(call(request),/test-commit-failed/);failCommit=false;assert.equal(snapshot(),before)
  const result=await call(request)
  assert.equal(result.isolated,true);assert.equal(result.cardId,first.cardId)
  const afterSeed=snapshot(),otherBefore=snapshot(b.worldId)
  db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON')
  const next={...request,proof:result.proof}
  const read=await call({...next,stage:'read'});assert.deepEqual(read,{...result,stage:'read'});assert.equal(snapshot(),afterSeed)
  const deleted=await call({...next,stage:'delete'})
  assert.equal(deleted.deleted,true);assert.equal(snapshot(b.worldId),otherBefore)
  const aRows=db.prepare('SELECT content,status,owner_id,conversation_id FROM memories WHERE world_id=? AND id=?').get(a.worldId,result.proof.a.memory)
  assert.equal(aRows.content,'P7 合成世界甲 私有记忆');assert.equal(aRows.status,'stale');assert.equal(aRows.owner_id,a.instanceId)
  assert.equal(db.prepare('SELECT count(*) AS n FROM memory_sources WHERE world_id=? AND memory_id=? AND message_id=? AND message_revision=1').get(a.worldId,result.proof.a.memory,result.proof.a.source).n,1)
  assert.equal(db.prepare('SELECT action_relationship_id FROM world_events WHERE world_id=? AND id=?').get(a.worldId,result.proof.a.event).action_relationship_id,result.proof.a.relationship)
  assert.equal(db.prepare('SELECT coalesce(deleted,0) AS deleted, revision FROM messages WHERE world_id=? AND id=?').get(a.worldId,result.proof.a.source).deleted,1)
  const after=snapshot();assert.notEqual(after,afterSeed)
  db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON')
  assert.deepEqual(await call({...next,stage:'deleted-read'}),{...deleted,stage:'deleted-read'})
  assert.equal(snapshot(),after)
})

test('both traversals match fixed world isolation SQL',()=>{for(const map of Object.values(observations))assert.deepEqual(Object.fromEntries([...map].sort()),WORLD_ISOLATION_STATEMENTS)})
