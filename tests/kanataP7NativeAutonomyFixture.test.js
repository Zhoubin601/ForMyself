import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { mkdtempSync,rmSync,readFileSync } from 'node:fs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { execFileSync } from 'node:child_process'
import { runInNewContext } from 'node:vm'
import { AUTONOMY_STATEMENTS } from '../scripts/kanata-native-autonomy-statements.mjs'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { kanataSqliteFixture,kanataFixtureCommands } from './helpers/kanataSqliteFixture.js'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { runKanataP7NativeAutonomyFixture } from '../src/application/kanataP7NativeAutonomyFixture.js'

const seenModes={direct:new Map(),asset:new Map()}
for(const assetMode of [false,true])for(const existingPolicy of [true,false])test('signed rule fixture bounded catch-up, zero social, independent flags, disable/reopen and transaction rollback '+(assetMode?'exact detached asset':'direct computation')+' policy '+(existingPolicy?'exists':'absent'),async t=>{
  const dir=mkdtempSync(join(tmpdir(),'p7-autonomy-')),file=join(dir,'store.db')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  let seq=0,live=true,revoke=false,failCommit=false,trace=false
  const statements=new Map()
  const tools={id:()=>`p7-autonomy-${++seq}`,clock:()=>0}
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({
        async query(sql,args=[]){if(trace)statements.set(sql,'query');return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){if(trace)statements.set(sql,/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write');const affectedRows=Number(db.prepare(sql).run(...args).changes);if(revoke)live=false;return {affectedRows}},
      })
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return result
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const worldId=fixture.worlds[0].id,other=fixture.worlds[1].id
  if(!existingPolicy){
    db.prepare('DELETE FROM autonomy_policies WHERE world_id=?').run(worldId)
  }
  const actors=fixture.instances.filter(i=>i.worldId===worldId).slice(0,2).map(i=>i.id)
  assert.equal(actors.length,2)
  const W=1800000,watermark=fixture.worlds[0].lastSimulatedAt,anchor=Math.ceil(watermark/W)*W
  const request={worldId,actors,phase:'start',watermark}
  const rows=(table,where='',args=[])=>db.prepare('SELECT * FROM '+table+' '+where+' ORDER BY rowid').all(...args)
  const tables=['worlds','character_instances','world_events','world_effects','background_tasks','messages','usage_events','autonomy_policies','virtual_schedules']
  const snapshot=()=>JSON.stringify(tables.map(table=>rows(table)))
  const others=()=>JSON.stringify(tables.map(table=>rows(table,table==='worlds'?'WHERE id=?':'WHERE world_id=?',[other])))
  const unchanged=()=>JSON.stringify(['messages','usage_events'].map(table=>rows(table)))
  const before=snapshot(),otherBefore=others(),unchangedBefore=unchanged()
  const assertOwner=()=>{if(!live)throw Error('expired-owner')}
  let asset,catalog
  if(assetMode){
    execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
    execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
    asset=readFileSync(join(dir,'kanata-sqlite-native-autonomy.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
    assert.deepEqual(JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-autonomy-statements.json'),'utf8')),AUTONOMY_STATEMENTS)
    for(const [id,mode] of Object.entries(AUTONOMY_STATEMENTS)){
      assert.equal(catalog[id]?.mode,mode);assert.equal(catalog[id]?.phase,'business')
    }
  }
  async function invoke(request){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('autonomy asset timeout')),5000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={mode:'autonomy-rule-fixture',operationKey:'c0e333f2-1c0e-4a24-9294-'+String(++seq).padStart(12,'0'),request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=AUTONOMY_STATEMENTS[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length)
            statements.set(entry.sql,mode)
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(mode,'write')
            const affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes)
            if(revoke)live=false
            return ok({affectedRows})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        runInNewContext(asset,{window:{P7AutonomyFixture:bridge},TextEncoder,TextDecoder})
      })
      if(result.op!=='finish')throw Error(result.code)
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return result.receipt
    }catch(e){db.exec('ROLLBACK');throw e}
  }
  const call=async request=>{trace=true;try{return assetMode?await invoke(request):await runKanataP7NativeAutonomyFixture({request,operation,tools,assertOwner})}finally{trace=false}}
  await assert.rejects(call({...request,actors:[actors[0],fixture.instances.find(i=>i.worldId===other).id]}),/P7_AUTONOMY_FIXTURE_REFUSED/)
  await assert.rejects(call({...request,watermark:watermark+1}),/P7_AUTONOMY_FIXTURE_REFUSED/)
  revoke=true;await assert.rejects(call(request),/expired-owner|P7_AUTONOMY_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snapshot(),before)
  failCommit=true;await assert.rejects(call(request),/injected commit failure/);failCommit=false;assert.equal(snapshot(),before)
  const result=await call(request)
  assert.deepEqual({...result,events:0},{worldId,phase:'start',watermark:anchor+24*W,windows:6,skippedMs:18*W,
    events:0,firstStart:anchor+18*W,socialBlocked:true,autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:false})
  assert.ok(result.events>=2)
  assert.equal(others(),otherBefore);assert.equal(unchanged(),unchangedBefore)
  const tasks=()=>db.prepare("SELECT id,metadata_json FROM background_tasks WHERE world_id=? AND kind='world' ORDER BY not_before").all(worldId)
  assert.equal(tasks().length,6)
  const first=JSON.parse(tasks()[0].metadata_json).simulationWindow
  assert.equal(first.start,result.firstStart);assert.equal(first.skippedMs,result.skippedMs)
  const firstState=snapshot()
  db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON')
  assert.equal(snapshot(),firstState)
  const resumed=await call({...request,phase:'resume',watermark:result.watermark})
  assert.equal(resumed.watermark,result.watermark+9*W)
  assert.equal(resumed.firstStart,result.watermark+8*W)
  assert.equal(resumed.skippedMs,0);assert.equal(resumed.windows,1);assert.equal(resumed.socialBlocked,true)
  assert.deepEqual([resumed.autonomyEnabled,resumed.proactiveEnabled,resumed.notificationsEnabled],[true,false,true])
  assert.equal(tasks().length,7)
  const last=JSON.parse(tasks().at(-1).metadata_json).simulationWindow
  assert.equal(last.start,result.watermark+8*W);assert.equal(last.end,resumed.watermark)
  assert.equal(others(),otherBefore);assert.equal(unchanged(),unchangedBefore)
  const final=snapshot();db.close();db=new DatabaseSync(file)
  assert.equal(snapshot(),final)
  const manifest=Object.fromEntries([...statements].map(([sql,mode])=>[sha256Text(sql),mode]).sort())
  for(const [id,mode] of Object.entries(manifest))seenModes[assetMode?'asset':'direct'].set(id,mode)
  for(const [id,mode] of Object.entries(manifest))assert.equal(AUTONOMY_STATEMENTS[id],mode)
})

test('all audited statement modes across both policy paths match the fixed native catalog',()=>{
  const canonical=m=>Object.fromEntries([...m].sort())
  const direct=canonical(seenModes.direct)
  assert.deepEqual(direct,AUTONOMY_STATEMENTS)
  assert.deepEqual(canonical(seenModes.asset),AUTONOMY_STATEMENTS)
})
