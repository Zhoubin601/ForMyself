import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {mkdtempSync,rmSync,readFileSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {randomUUID} from 'node:crypto'
import {runInNewContext} from 'node:vm'
import {execFileSync} from 'node:child_process'
import {CONTACT_STATEMENTS} from '../scripts/kanata-native-contact-statements.mjs'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'
import {runKanataP7NativeContactFixture} from '../src/application/kanataP7NativeContactFixture.js'

const seen={direct:new Map(),asset:new Map()}
const nativeSource=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeContactRehearsal.java',import.meta.url),'utf8')
const nativeSelects=[...nativeSource.matchAll(/"(SELECT [^"\n]+)"/g)].map(m=>m[1])
const nativeIds=[...nativeSource.split('IDS=java.util.Set.of(')[1].split(');')[0].matchAll(/"([0-9a-f]{64})"/g)].map(m=>m[1]).sort()
for(const useAsset of [false,true])for(const existingPolicy of [false,true])test('signed native contact: commit, independent claim/settlement and cold no-replay '+(useAsset?'asset':'direct')+' policy '+existingPolicy,async t=>{
  const dir=mkdtempSync(join(tmpdir(),'p7-contact-')),file=join(dir,'store.db')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  let trace=false,live=true,revoke=false,failCommit=false
  const statements=new Map()
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const value=await action({
        async query(sql,args=[]){if(trace)statements.set(sql,'query');return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){if(trace)statements.set(sql,/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write');const result={affectedRows:Number(db.prepare(sql).run(...args).changes)};if(revoke)live=false;return result},
      })
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return value
    }catch(error){db.exec('ROLLBACK');throw error}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const worldId=fixture.worlds[0].id,other=fixture.worlds[1].id,instanceId=fixture.instances[0].id
  const conversationId=fixture.conversations.find(c=>c.worldId===worldId&&c.type==='private'&&c.participantIds.includes(instanceId)).id
  if(!existingPolicy)db.prepare('DELETE FROM autonomy_policies WHERE world_id=?').run(worldId)
  const rowset=(table,where='',args=[])=>db.prepare('SELECT * FROM '+table+' '+where+' ORDER BY rowid').all(...args)
  const tables=['worlds','character_instances','messages','background_tasks','usage_events','autonomy_policies','virtual_schedules','virtual_schedule_days','world_events','world_effects']
  for(const sql of nativeSelects)db.prepare(sql) // independently compile exact Java oracle SQL against the v5 schema
  const snapshot=()=>JSON.stringify(tables.map(x=>rowset(x)))
  const others=()=>JSON.stringify(tables.map(x=>rowset(x,x==='worlds'?'WHERE id=?':'WHERE world_id=?',[other])))
  const original=snapshot(),otherOriginal=others()
  const unchanged=()=>JSON.stringify(['usage_events','virtual_schedules','virtual_schedule_days'].map(x=>rowset(x)))
  const unchangedBefore=unchanged()
  const assertOwner=()=>{if(!live)throw Error('expired-owner')}
  let asset,catalog
  if(useAsset){
    execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
    asset=readFileSync(join(dir,'kanata-sqlite-native-contact.js'),'utf8')
    assert.deepEqual(JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-contact-statements.json'),'utf8')),CONTACT_STATEMENTS)
    execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
    catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
  }
  async function invoke(request){
    db.exec('BEGIN IMMEDIATE')
    try{
      const receipt=await new Promise((resolve,reject)=>{
        const timer=setTimeout(()=>reject(Error('contact asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={mode:'contact-lifecycle-fixture',operationKey:randomUUID(),request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timer);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id]
            assert.ok(entry&&entry.arity===req.args.length&&entry.phase==='business'&&CONTACT_STATEMENTS[req.id]===entry.mode)
            statements.set(entry.sql,entry.mode)
            if(req.op==='query'){assert.equal(entry.mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute');assert.equal(entry.mode,'write')
            const affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes)
            if(revoke)live=false
            return ok({affectedRows})
          }catch(error){clearTimeout(timer);reject(error);return '{"ok":false}'}
        }}
        runInNewContext(asset,{window:{P7ContactFixture:bridge},TextEncoder,TextDecoder})
      })
      if(receipt.op!=='finish')throw Error(receipt.code)
      if(failCommit)throw Error('injected commit failure')
      db.exec('COMMIT');return receipt.receipt
    }catch(error){db.exec('ROLLBACK');throw error}
  }
  const call=async request=>{
    trace=true
    try{
      const key=randomUUID();let n=0
      return useAsset?await invoke(request):await runKanataP7NativeContactFixture({operation,request,assertOwner,tools:{id:()=>`contact-${key}-${++n}`,clock:()=>request.now}})
    }finally{trace=false}
  }
  let now=Date.UTC(2026,10,25,4)
  const seed=enabled=>({worldId,conversationId,instanceId,now,phase:'generate',notificationsEnabled:enabled,taskId:null,messageId:null,outcome:'none'})
  const read=(receipt,phase,outcome)=>({worldId,conversationId,instanceId,now:now+120001,phase,notificationsEnabled:receipt.notificationsEnabled,taskId:receipt.taskId,messageId:receipt.messageId,outcome})
  const state=receipt=>db.prepare("SELECT state,notification_id,json_extract(metadata_json,'$.contact.notificationState') AS ns FROM background_tasks WHERE world_id=? AND id=?").get(worldId,receipt.taskId)
  const check=(receipt,expected)=>{
    assert.equal(state(receipt).state,'succeeded');assert.equal(state(receipt).ns,expected)
    assert.equal(state(receipt).notification_id,receipt.notificationId)
    const rows=db.prepare('SELECT id,role,sender_id,conversation_id FROM messages WHERE world_id=? AND turn_id=?').all(worldId,receipt.taskId)
    assert.equal(rows.length,1);assert.equal(rows[0].id,receipt.messageId);assert.equal(rows[0].role,'assistant')
    assert.equal(rows[0].sender_id,instanceId);assert.equal(rows[0].conversation_id,conversationId)
    assert.equal(others(),otherOriginal);assert.equal(unchanged(),unchangedBefore)
  }
  const cold=()=>{const before=snapshot();db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON');assert.equal(snapshot(),before)}
  await assert.rejects(call({...seed(true),instanceId:fixture.instances.find(i=>i.worldId===other).id}),/P7_CONTACT_FIXTURE_REFUSED/)
  revoke=true;await assert.rejects(call(seed(true)),/expired-owner|P7_CONTACT_NATIVE_REFUSED/);revoke=false;live=true;assert.equal(snapshot(),original)
  failCommit=true;await assert.rejects(call(seed(true)),/injected commit failure/);failCommit=false;assert.equal(snapshot(),original)
  const off=await call(seed(false));check(off,'none');cold();check(off,'none')
  await call(read(off,'read','none'))
  await assert.rejects(call({...read(off,'claim','dispatching'),notificationsEnabled:true}),/CONTACT_NOTIFICATION_DISABLED|P7_CONTACT_FIXTURE_FAILED/)
  check(off,'none')
  const cases=['denied','sent','failed','dispatching']
  for(const expected of cases){
    now+=24*3600000
    const item=await call(seed(true));check(item,'none');cold()
    await assert.rejects(call({...read(item,'claim','dispatching'),messageId:off.messageId}),/P7_CONTACT_FIXTURE_REFUSED/)
    const claim=read(item,'claim','dispatching')
    failCommit=true;await assert.rejects(call(claim),/injected commit failure/);failCommit=false;check(item,'none')
    await call(claim);check(item,'dispatching');cold()
    await call(read(item,'read','dispatching'))
    await assert.rejects(call(claim),/P7_CONTACT_FIXTURE_REFUSED/)
    if(expected!=='dispatching'){
      await call(read(item,'settle',expected));check(item,expected);cold()
      await call(read(item,'read',expected))
      await assert.rejects(call(read(item,'settle','sent')),/P7_CONTACT_FIXTURE_REFUSED/)
    }else check(item,'dispatching')
    await assert.rejects(call(seed(true)),/P7_CONTACT_FIXTURE_REFUSED/)
    check(item,expected)
  }
  assert.equal(db.prepare("SELECT count(*) AS n FROM background_tasks WHERE kind='proactive' AND state='succeeded'").get().n,5)
  const manifest=Object.fromEntries([...statements].map(([sql,mode])=>[sha256Text(sql),mode]).sort())
  for(const [id,mode] of Object.entries(manifest)){assert.equal(CONTACT_STATEMENTS[id],mode);seen[useAsset?'asset':'direct'].set(id,mode)}
})
test('direct and exact compiled contact branches use precisely the audited no-DDL catalog',()=>{
  assert.deepEqual(nativeIds,Object.keys(CONTACT_STATEMENTS).sort())
  assert(nativeSelects.length>=15)
  assert.deepEqual(Object.fromEntries([...seen.direct].sort()),CONTACT_STATEMENTS)
  assert.deepEqual(Object.fromEntries([...seen.asset].sort()),CONTACT_STATEMENTS)
})
