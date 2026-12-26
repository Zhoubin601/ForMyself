import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {mkdtempSync,rmSync,readFileSync} from 'node:fs'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {execFileSync} from 'node:child_process'
import {runInNewContext} from 'node:vm'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'
import {createKanataAutonomyRepository,autonomyWrites} from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'
import {mutateVirtualScheduleControl} from '../src/features/chat/storage/sqlite/kanataVirtualScheduleControl.js'
import {runKanataP7NativeManualWindow,manualWindowProof} from '../src/application/kanataP7NativeManualWindow.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'
import {MANUAL_WINDOW_STATEMENTS} from '../scripts/kanata-native-manual-window-statements.mjs'
const observed={direct:new Map(),bundle:new Map()}
let asset,catalog,directory
function bundle(){
  if(!asset){
    directory=mkdtempSync(join(tmpdir(),'p7-manual-window-assets-'))
    execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',directory])
    execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',directory])
    asset=readFileSync(join(directory,'kanata-sqlite-native-manual-window.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(directory,'kanata-sqlite-catalog.json'),'utf8')).statements
    assert.deepEqual(JSON.parse(readFileSync(join(directory,'kanata-sqlite-native-manual-window-statements.json'),'utf8')),MANUAL_WINDOW_STATEMENTS)
    const proof=catalog[sha256Text(manualWindowProof)]
    assert.equal(proof?.sql,manualWindowProof);assert.equal(proof?.mode,'query');assert.equal(proof?.phase,'business');assert.equal(proof?.arity,2)
    for(const [id,mode] of Object.entries(MANUAL_WINDOW_STATEMENTS)){
      assert.equal(catalog[id]?.phase,'business');assert.equal(catalog[id]?.mode,mode)
    }
  }
  return asset
}
test.after(()=>{if(directory)rmSync(directory,{recursive:true,force:true})})


for(const assetMode of [false,true])for(const existingPolicy of [true,false])for(const scenario of ['rest','move','none'])test('P7 explicit deterministic window: stale/disabled/rollback refuse; six durable scoped windows skip old backlog without provider '+existingPolicy+' '+scenario+' '+(assetMode?'bundle':'direct'),async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  let seq=0,fail=false,writes=0,trace=false;const modes=new Map()
  const operation={async transaction(action){db.exec('BEGIN IMMEDIATE');try{
    const result=await action({async query(sql,args=[]){if(trace)modes.set(sha256Text(sql),'query');return db.prepare(sql).all(...args)},async execute(sql,args=[]){
      if(trace)modes.set(sha256Text(sql),/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write');const affectedRows=Number(db.prepare(sql).run(...args).changes)
      if(fail&&++writes===2)throw Error('injected interruption');return {affectedRows}}})
    db.exec('COMMIT');return result
  }catch(e){db.exec('ROLLBACK');throw e}}}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const worldId=fixture.worlds[0].id,other=fixture.worlds[1].id,W=1800000,anchor=2*W,now=anchor+24*W
  const id=()=>`window-manual-${++seq}`,repo=createKanataAutonomyRepository(operation,{id,clock:()=>anchor})
  const current=()=>repo.activityControl(worldId)
  const invokeAsset=async request=>{
    const script=bundle()
    db.exec('BEGIN IMMEDIATE')
    try{
      const outcome=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('manual-window asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        let issued=false
        const scope={key:'c0e333f2-1c0e-4a24-9294-'+String(++seq).padStart(12,'0'),now,request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope'){assert.equal(issued,false);issued=true;return ok(scope)}
            assert.ok(issued)
            if(req.op==='current')return ok(null)
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            const entry=catalog[req.id],mode=MANUAL_WINDOW_STATEMENTS[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length)
            modes.set(req.id,mode)
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute')
            let affectedRows
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);affectedRows=0}
            else {assert.equal(mode,'write');affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes)}
            if(fail&&++writes===2)return '{"ok":false}'
            return ok({affectedRows})
          }catch(error){clearTimeout(timeout);reject(error);return '{"ok":false}'}
        }}
        runInNewContext(script,{window:{P7ManualWindow:bridge},TextEncoder,TextDecoder})
      })
      if(outcome.op!=='finish')throw Error('P7_MANUAL_WINDOW_REFUSED')
      db.exec('COMMIT');return outcome.receipt
    }catch(error){db.exec('ROLLBACK');throw error}
  }
  const call=async request=>{trace=true;try{return assetMode?await invokeAsset(request):await runKanataP7NativeManualWindow({request,operation,assertOwner:()=>{},id,now})}finally{trace=false}}
  let state=(await current()).world
  await assert.rejects(call({worldId,worldRevision:state.worldRevision,watermark:state.lastSimulatedAt}),/P7_MANUAL_WINDOW_REFUSED/)
  if(!existingPolicy)db.prepare('DELETE FROM autonomy_policies WHERE world_id=?').run(worldId)
  const actor=fixture.instances.find(v=>v.worldId===worldId)
  const enabled=await repo.setActorActivity(worldId,state.worldRevision,actor.id,actor.revision,{autonomyEnabled:true,proactiveEnabled:false},anchor)
  await repo.setWorldActivityControl(worldId,enabled.world.worldRevision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},anchor)
  state=(await current()).world
  const scheduleRequest=scenario==='none'?{type:'delete',worldId,actorId:actor.id,worldRevision:state.worldRevision,scheduleId:'schedule-one',scheduleRevision:1}:
    {type:'edit',worldId,actorId:actor.id,worldRevision:state.worldRevision,scheduleId:'schedule-one',scheduleRevision:1,
      fields:{daysMask:127,startMinute:0,endMinute:1440,location:'合成手动地点',activity:'合成手动活动',resting:scenario==='rest'}}
  await mutateVirtualScheduleControl({request:scheduleRequest,operation,clock:()=>anchor,id,assertOwner:()=>{}})
  if(scenario==='move'){
    const otherActor=fixture.instances.find(v=>v.worldId===worldId&&v.id!==actor.id)
    const scope=await current()
    const active=await repo.setActorActivity(worldId,scope.world.worldRevision,otherActor.id,otherActor.revision,{autonomyEnabled:true,proactiveEnabled:false},anchor)
    await mutateVirtualScheduleControl({request:{type:'create',worldId,actorId:otherActor.id,worldRevision:active.world.worldRevision,
      fields:{daysMask:127,startMinute:0,endMinute:1440,location:'合成第二地点',activity:'合成第二活动',resting:false}},operation,clock:()=>anchor,id,assertOwner:()=>{}})
  }
  state=(await current()).world
  const request={worldId,worldRevision:state.worldRevision,watermark:state.lastSimulatedAt}
  const rows=(table,where='',args=[])=>db.prepare('SELECT * FROM '+table+' '+where+' ORDER BY rowid').all(...args)
  const snapshot=()=>JSON.stringify(['worlds','world_events','world_effects','character_instances','background_tasks','messages','usage_events'].map(t=>rows(t)))
  const unrelated=()=>JSON.stringify(['worlds','world_events','world_effects','character_instances','background_tasks','messages','usage_events'].map(t=>rows(t,t==='worlds'?'WHERE id=?':'WHERE world_id=?',[other])))
  const before=snapshot(),otherBefore=unrelated(),usage=rows('usage_events'),messages=rows('messages')
  fail=true;await assert.rejects(call(request),assetMode?/P7_MANUAL_WINDOW_REFUSED/:/injected interruption/);fail=false;assert.equal(snapshot(),before)
  let cursor=request,windows=0,skipped=0,events=0
  for(let i=0;i<6;i++){
    const r=await call(cursor);assert.equal(r.windows,1);windows+=r.windows;skipped+=r.skippedMs;events+=r.events
    const start=r.from+r.skippedMs,key=`world-window-v1:${Math.floor(start/W)}:${r.watermark}`
    const proof=db.prepare(manualWindowProof).get(worldId,key)
    assert.equal(proof.state,'succeeded');assert.equal(proof.source_revision,request.worldRevision);assert.equal(proof.attempt,1)
    assert.equal(proof.not_before,start);assert.equal(proof.lease_until,0);assert.equal(proof.window_task_id,null)
    assert.equal(proof.start,start);assert.equal(proof.end,r.watermark);assert.equal(proof.skipped,r.skippedMs);assert.equal(proof.zone,'Asia/Shanghai')
    assert.equal(proof.sources,0);assert.equal(proof.memories,0);assert.equal(proof.social,0);assert.equal(proof.events,r.events);assert.equal(proof.verified,r.events)

    if(i===0)await assert.rejects(call(cursor),/P7_MANUAL_WINDOW_REFUSED/)
    cursor={...cursor,watermark:r.watermark}
    assert.equal(r.more,i<5)
  }
  assert.equal(windows,6);if(scenario!=='none')assert.ok(events>0);assert.equal(skipped,18*W);assert.equal(cursor.watermark,now)
  const final=snapshot(),noDue=await call(cursor);assert.equal(noDue.windows,0);assert.equal(snapshot(),final)
  assert.equal(unrelated(),otherBefore);assert.deepEqual(rows('usage_events'),usage);assert.deepEqual(rows('messages'),messages)
  assert.equal(db.prepare("SELECT count(*) AS n FROM background_tasks WHERE world_id=? AND kind='world'").get(worldId).n,6)
  assert.ok(modes.size>5)
  for(const [id,mode] of modes){assert.equal(MANUAL_WINDOW_STATEMENTS[id],mode);observed[assetMode?'bundle':'direct'].set(id,mode)}
})

test('actual manual-window statement union exactly matches signed catalog allowlist',()=>{assert.deepEqual(Object.fromEntries([...observed.direct].sort()),MANUAL_WINDOW_STATEMENTS);assert.deepEqual(Object.fromEntries([...observed.bundle].sort()),MANUAL_WINDOW_STATEMENTS)})

test('native manual window proof and 47 modes exactly match shared source catalog',()=>{
  const java=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeManualWindow.java','utf8')
  const constants=Object.fromEntries([...java.matchAll(/Map\.entry\("([0-9a-f]{64})","(query|write|ddl)"\)/g)].map(row=>[row[1],row[2]]))
  assert.deepEqual(constants,MANUAL_WINDOW_STATEMENTS)
  const proof=java.match(/static final String PROOF=([\s\S]*?);/)?.[1]
  assert.equal(proof.match(/"(?:(?:\\.)|[^"\\])*"/g).map(JSON.parse).join(''),manualWindowProof)
  const seeded=java.match(/private static final String ADVANCE=([\s\S]*?);/)?.[1]
  const seedSql=seeded.match(/"(?:(?:\\.)|[^"\\])*"/g).map(JSON.parse).join('')
  assert.ok(autonomyWrites.includes(seedSql))
  const commands=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeChatCommand.java','utf8')
  assert.ok(!commands.includes('FixtureSeed'))

})
