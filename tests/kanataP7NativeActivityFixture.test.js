import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { mkdtempSync,rmSync,readFileSync } from 'node:fs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { execFileSync } from 'node:child_process'
import { runInNewContext } from 'node:vm'
import { ACTIVITY_STATEMENTS } from '../scripts/kanata-native-activity-statements.mjs'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { kanataSqliteFixture,kanataFixtureCommands } from './helpers/kanataSqliteFixture.js'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { createKanataConversationRepository } from '../src/features/chat/storage/sqlite/kanataConversationRepository.js'
import { createKanataUsageRepository } from '../src/features/chat/storage/sqlite/kanataUsageRepository.js'
import { runKanataP7NativeActivityFixture } from '../src/application/kanataP7NativeActivityFixture.js'

import { ownerActivityIdentity,ownerActivityQueries,ownerPrivateScene,ownerPrivateSceneMessages,ownerGroupScene,createKanataEventRepository } from '../src/features/chat/storage/sqlite/kanataEventRepository.js'
import { orderRequired } from '../src/features/chat/storage/sqlite/kanataArrayOrder.js'

const sqlSource=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeWorldActivityView.java','utf8')
const nativeSql=Object.fromEntries([...sqlSource.matchAll(/^ {8}([A-Z_]+)\(((?:"(?:[^"\\]|\\.)*"\s*(?:\+\s*)?)+),(\d+)\)[,;]/gm)].map(match=>[
  match[1],{sql:[...match[2].matchAll(/"(?:[^"\\]|\\.)*"/g)].map(part=>JSON.parse(part[0])).join(''),arity:Number(match[3])}]))
const expected={OWNER:[ownerActivityIdentity,1],ORDER:[orderRequired,1],ORDINARY:[ownerActivityQueries.ordinary,3],
  GOD:[ownerActivityQueries.god,3],PRIVATE_SCENE:[ownerPrivateScene,2],GROUP_SCENE:[ownerGroupScene,3],SCENE_MESSAGES:[ownerPrivateSceneMessages,4]}
test('native world activity uses exact seven shared business queries',()=>{
  assert.deepEqual(nativeSql,Object.fromEntries(Object.entries(expected).map(([key,[sql,arity]])=>[key,{sql,arity}])))
})
async function verifyNativeActivity(db,operation,tools,worldId,otherWorldId,seed,deleted){
  const before=JSON.stringify(db.prepare('SELECT * FROM world_events ORDER BY rowid').all())
  const query=(mode,...args)=>db.prepare(nativeSql[mode].sql).all(...args)
  const owner=query('OWNER',worldId);assert.equal(owner.length,1)
  assert.equal(query('ORDER',worldId).length,0)
  const eventRepo=createKanataEventRepository(operation,tools)
  for(const mode of ['ordinary','god']){
    const rows=query(mode.toUpperCase(),worldId,owner[0].id,null)
    const page=await eventRepo.userActivityPage(worldId,mode)
    const entries=rows.slice(0,30).map(row=>({id:row.id,status:row.status,visibility:row.visibility,effectiveAt:row.effective_at,revision:row.revision,
      summary:Array.from(row.preview).slice(0,2000).join(''),truncated:Array.from(row.preview).length>2000,privateScene:row.private_scene===1,groupScene:row.group_scene===1}))
    assert.deepEqual(entries,page.entries)
    assert.ok(entries.some(row=>row.id===seed.proof.publicId));assert.ok(entries.some(row=>row.id===seed.proof.memberId))
    assert.equal(entries.some(row=>row.id===seed.proof.hiddenId),mode==='god')
    if(mode==='ordinary')assert.ok(entries.every(row=>!row.privateScene&&!row.groupScene))
  }
  const sceneMode=seed.channel==='group'?'GROUP_SCENE':'PRIVATE_SCENE'
  const args=seed.channel==='group'?[worldId,owner[0].id,seed.proof.sceneId]:[worldId,seed.proof.sceneId]
  const tasks=query(sceneMode,...args)
  if(deleted){
    // Shared message revision marks the dependent event needsReview; its
    // committed-scene query now returns zero rows, before reading messages.
    assert.equal(tasks.length,0)
    assert.ok((await eventRepo.userActivityPage(worldId,'god')).entries.some(row=>row.id===seed.proof.sceneId&&!row.privateScene&&!row.groupScene))
  }else{
    assert.equal(tasks.length,1)
    const rows=query('SCENE_MESSAGES',worldId,seed.proof.sceneId,tasks[0].id,tasks[0].conversation_id)
    assert.equal(rows.length,2);assert.ok(rows.some(row=>row.id===seed.proof.messageId))
  }
  assert.equal(query('PRIVATE_SCENE',otherWorldId,seed.proof.sceneId).length,0)
  assert.equal(query('GROUP_SCENE',otherWorldId,owner[0].id,seed.proof.sceneId).length,0)
  assert.equal(JSON.stringify(db.prepare('SELECT * FROM world_events ORDER BY rowid').all()),before)
  assert.equal(query('OWNER','missing-world').length,0)
}

const observations={direct:new Map(),asset:new Map()}
for(const assetMode of [false,true])for(const existing of [true,false])for(const channel of ['private','group'])test('P7 activity actual social scene, scoped visibility, cold read and deleted refusal, policy '+existing+' '+channel+' '+(assetMode?'exact asset':'direct'),async t=>{
  const all=observations[assetMode?'asset':'direct']
  const dir=mkdtempSync(join(tmpdir(),'p7-activity-')),file=join(dir,'store.db')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  let seq=0,live=true,revoke=false,failCommit=false,trace=false,readOnly=false
  const tools={id:()=>`p7-activity-${++seq}`,clock:()=>0}
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({
        async query(sql,args=[]){if(trace)all.set(sha256Text(sql),'query');return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){assert.equal(readOnly,false,'cold read must not execute SQL writes');if(trace)all.set(sha256Text(sql),/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write');const affectedRows=Number(db.prepare(sql).run(...args).changes);if(revoke)live=false;return {affectedRows}},
      })
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return result
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const worldId=fixture.worlds[0].id,otherWorldId=fixture.worlds[1].id
  if(!existing)db.prepare('DELETE FROM autonomy_policies WHERE world_id=?').run(worldId)
  const usage=createKanataUsageRepository(operation)
  const otherConversation=fixture.conversations.find(c=>c.worldId===otherWorldId)
  const otherActor=fixture.instances.find(i=>i.worldId===otherWorldId)
  const base={...fixture.usageEvents[0],worldId:otherWorldId,conversationId:otherConversation.id,instanceId:otherActor.id,
    model:'deepseek-v4-flash',officialProvider:true,turnId:'synthetic-accounting-turn',purpose:'chat'}
  await usage.record({...base,id:'activity-usage-measured',usage:{promptTokens:19,completionTokens:7,cacheHitTokens:3}})
  await usage.record({...base,id:'activity-usage-failed',status:'failed',errorCode:'HTTP_415',usage:null,estimatedInputTokens:11,estimatedOutputTokens:0})
  await usage.record({...base,id:'activity-usage-pending',status:'pending',finishedAt:null,finishReason:'',usage:null,estimatedInputTokens:13,estimatedOutputTokens:0})
  const actors=fixture.instances.filter(i=>i.worldId===worldId).slice(0,2).map(i=>i.id)
  const groupId=(await createKanataConversationRepository(operation).createGroup(worldId,{title:'合成活动群',instanceIds:actors},{id:'0-p7-activity-group',commandId:'p7-activity-group-create'})).id
  const request={worldId,otherWorldId,actors,stage:'seed',channel,groupId}
  const tables=['worlds','world_events','event_participants','event_sources','event_array_order','world_effects','background_tasks','messages','usage_events','autonomy_policies','virtual_schedules','conversations','conversation_participants']
  const rows=(table,where='',args=[])=>db.prepare('SELECT * FROM '+table+' '+where+' ORDER BY rowid').all(...args)
  const snapshot=()=>JSON.stringify(tables.map(table=>rows(table)))
  const others=()=>JSON.stringify(tables.map(table=>rows(table,table==='worlds'?'WHERE id=?':'WHERE world_id=?',[otherWorldId])))
  const assertOwner=()=>{if(!live)throw Error('expired-owner')}
  let prior
  if(channel==='group'){
    const seed=await runKanataP7NativeActivityFixture({request:{...request,channel:'private'},operation,tools,assertOwner})
    await runKanataP7NativeActivityFixture({request:{...request,channel:'private',stage:'delete',proof:seed.proof},operation,tools,assertOwner})
    prior=seed.proof
  }
  const before=snapshot(),otherBefore=others()
  let asset,catalog
  if(assetMode){
    execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
    execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
    asset=readFileSync(join(dir,'kanata-sqlite-native-activity.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
    assert.deepEqual(JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-activity-statements.json'),'utf8')),ACTIVITY_STATEMENTS)
    for(const [id,mode] of Object.entries(ACTIVITY_STATEMENTS)){
      assert.equal(catalog[id]?.mode,mode);assert.equal(catalog[id]?.phase,'business')
    }
  }
  async function invoke(request){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('activity asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={mode:'activity-fixture',operationKey:'c0e333f2-1c0e-4a24-9294-'+String(++seq).padStart(12,'0'),request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=ACTIVITY_STATEMENTS[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length)
            all.set(req.id,mode)
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute')
            assert.equal(readOnly,false,'cold read must not execute SQL writes')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(mode,'write')
            const affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes)
            if(revoke)live=false
            return ok({affectedRows})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        runInNewContext(asset,{window:{P7ActivityFixture:bridge},TextEncoder,TextDecoder})
      })
      if(result.op!=='finish')throw Error(result.code)
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return result.receipt
    }catch(e){db.exec('ROLLBACK');throw e}
  }
  const call=async request=>{trace=true;readOnly=request.stage==='read'||request.stage==='deleted-read';try{return assetMode?await invoke(request):await runKanataP7NativeActivityFixture({request,operation,tools,assertOwner})}finally{trace=false;readOnly=false}}

  await assert.rejects(call({...request,actors:[actors[0],fixture.instances.find(i=>i.worldId===otherWorldId).id]}),/P7_ACTIVITY_FIXTURE_REFUSED/)
  if(channel==='group'){await assert.rejects(call({...request,groupId:'wrong-group'}),/P7_ACTIVITY_FIXTURE_REFUSED/);assert.equal(snapshot(),before)}
  revoke=true;await assert.rejects(call(request),/expired-owner|P7_ACTIVITY_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snapshot(),before)
  failCommit=true;await assert.rejects(call(request),/injected commit failure/);failCommit=false;assert.equal(snapshot(),before)
  const seed=await call(request)
  assert.deepEqual([seed.ordinaryHidden,seed.godExplicit,seed.foreignDenied,seed.actorDenied,seed.deleted],[true,true,true,true,false])
  assert.equal(others(),otherBefore)
  assert.equal(seed.channel,channel);assert.equal(seed.proof.conversationId===groupId,channel==='group')
  const totals=seed.usage.total
  assert.equal(totals.count,4)
  assert.equal(totals.pending,1);assert.equal(totals.failed,1);assert.equal(totals.succeeded,2)
  assert.equal(totals.actualCount,2);assert.equal(totals.actualInput,29);assert.equal(totals.actualOutput,12)
  assert.equal(totals.estimatedCount,2);assert.equal(totals.estimatedInput,24);assert.equal(totals.estimatedOutput,0)
  assert.equal(totals.unpriced,1);assert.equal(totals.actualCost.count,1);assert.equal(totals.estimatedCost.count,1)
  assert.ok(Math.abs(totals.actualCost.minimumCny-(3*.04+16*2+7*8)/2e6)<1e-12)
  assert.ok(Math.abs(totals.estimatedCost.maximumCny-11*2/1e6)<1e-12)
  const next={...request,proof:seed.proof}
  await verifyNativeActivity(db,operation,tools,worldId,otherWorldId,seed,false)
  const persisted=snapshot();db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON')
  assert.equal(snapshot(),persisted)
  assert.deepEqual(await call({...next,stage:'read'}),{...seed,stage:'read'})
  await verifyNativeActivity(db,operation,tools,worldId,otherWorldId,seed,false)
  assert.equal(snapshot(),persisted)
  const deleted=await call({...next,stage:'delete'})
  assert.equal(deleted.deleted,true)
  assert.equal(db.prepare('SELECT deleted FROM messages WHERE id=?').get(seed.proof.messageId).deleted,1)
  await verifyNativeActivity(db,operation,tools,worldId,otherWorldId,seed,true)
  const after=snapshot();db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON')
  assert.equal(snapshot(),after)
  assert.deepEqual(await call({...next,stage:'deleted-read'}),{...deleted,stage:'deleted-read'})
  await verifyNativeActivity(db,operation,tools,worldId,otherWorldId,seed,true)
  assert.equal(snapshot(),after);assert.equal(others(),otherBefore)
  if(prior){
    assert.equal(db.prepare('SELECT deleted FROM messages WHERE id=?').get(prior.messageId).deleted,1)
    assert.equal(db.prepare('SELECT count(*) AS n FROM world_events WHERE id=?').get(prior.sceneId).n,1)
  }
})
test('both traversals match the exact fixed activity manifest',()=>{for(const observed of Object.values(observations))assert.deepEqual(Object.fromEntries([...observed].sort()),ACTIVITY_STATEMENTS)})
