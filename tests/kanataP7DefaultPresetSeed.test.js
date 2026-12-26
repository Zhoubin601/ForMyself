import assert from 'node:assert/strict'
import test from 'node:test'
import { readFileSync } from 'node:fs'
import { DatabaseSync } from 'node:sqlite'
import { buildPresetSeedPlan, materializePresetRows, actualPresetRows, presetCounts, presetTables, seedEmptyTables } from '../scripts/build-kanata-p7-preset-fixture.mjs'
import { migrationInsertColumns } from '../scripts/kanata-p7-legacy-migration-catalog.mjs'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'

const owner='p7-8157f7dc-5dd6-4eaf-bcd7-926eb5f4d575', time=1798183500000, zone='Asia/Shanghai'
const plan=buildPresetSeedPlan()
async function database(t) {
  const db=new DatabaseSync(':memory:')
  db.exec('PRAGMA foreign_keys=ON')
  await migrateKanataSchema( {transaction:async action=>{
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({
        query:async(sql,args=[])=>db.prepare(sql).all(...args),
        execute:async(sql,args=[])=>({affectedRows:Number(db.prepare(sql).run(...args).changes)}),
      })
      db.exec('COMMIT');return result
    }catch(e){db.exec('ROLLBACK');throw e}
  }})
  db.prepare('INSERT INTO dataset_metadata(singleton,user_id,data_version) VALUES(1,?,1)').run(owner)
  t.after(()=>db.close())
  return db
}
const count=(db,table)=>Number(db.prepare('SELECT count(*) AS n FROM '+table).get().n)
function snapshot(db) {
  return Object.fromEntries(['dataset_metadata',...seedEmptyTables].map(table=>[table,db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()]))
}
function seed(db,{failAt=-1,revokedAt=-1,expectedOwner=owner}={}) {
  db.exec('BEGIN IMMEDIATE')
  try {
    const metadata=db.prepare('SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1').get()
    assert.equal(metadata.user_id,expectedOwner);assert.equal(metadata.data_version,1)
    for(const table of seedEmptyTables)assert.equal(count(db,table),0,'nonempty '+table)
    const rows=materializePresetRows(plan,metadata.user_id,time,zone)
    let n=0
    for(const row of rows) {
      if(n===revokedAt)throw Error('synthetic owner revoked')
      if(n++===failAt)throw Error('synthetic interruption')
      assert.equal(db.prepare('INSERT INTO '+row.table+'('+migrationInsertColumns[row.table]+') VALUES('+row.params.map(()=>'?').join(',')+')').run(...row.params).changes,1)
    }
    // A final lease check before commit must roll back even a complete graph.
    if(n===revokedAt)throw Error('synthetic owner revoked')
    assert.equal(db.prepare('PRAGMA foreign_key_check').all().length,0)
    db.exec('COMMIT')
  }catch(e){db.exec('ROLLBACK');throw e}
}
test('signed preset row plan exactly matches the existing initializer and M5 mapping for actual owner and time', async t=>{
  const db=await database(t)
  const expected=actualPresetRows(owner,time,zone)
  assert.deepEqual(materializePresetRows(plan,owner,time,zone),expected)
  seed(db)
  for(const table of seedEmptyTables)assert.equal(count(db,table),presetCounts[table]??0,table)
  for(const table of presetTables) {
    const columns=migrationInsertColumns[table].split(',')
    const rows=db.prepare('SELECT '+columns.join(',')+' FROM '+table+' ORDER BY rowid').all()
    assert.deepEqual(rows.map(r=>columns.map(c=>r[c])),expected.filter(r=>r.table===table).map(r=>r.params))
  }
  assert.deepEqual(db.prepare('SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1').get(),Object.assign(Object.create(null),{user_id:owner,data_version:1}))
  assert.equal(count(db,'messages'),0)
  assert.equal(count(db,'background_tasks'),0)
  assert.equal(count(db,'life_grants'),0)
  assert.equal(count(db,'usage_events'),0)
  assert.equal(db.prepare("SELECT count(*) AS n FROM conversations WHERE type='private'").get().n,5)
  assert.equal(db.prepare("SELECT count(*) AS n FROM conversations WHERE type='group'").get().n,1)
  assert.equal(db.prepare("SELECT count(*) AS n FROM lorebook_entries l WHERE l.scope='character' AND l.visibility='private' AND (SELECT count(*) FROM lorebook_known_by k WHERE k.world_id=l.world_id AND k.entry_id=l.id AND k.participant_id=l.owner_instance_id)=1").get().n,5)
  assert.equal(db.prepare("SELECT count(*) AS n FROM relationships WHERE trust=0 AND intimacy=0 AND understanding=0").get().n,25)
  assert.equal(db.prepare('SELECT count(*) AS n FROM worlds WHERE autonomy_enabled=0 AND proactive_enabled=0 AND notifications_enabled=0').get().n,1)
  const all=snapshot(db)
  assert.throws(()=>seed(db),/nonempty/)
  assert.deepEqual(snapshot(db),all)
})
test('preset seed refuses other owner, rolls back partial or final-revoked graph, and never touches already populated data',async t=>{
  const db=await database(t),before=snapshot(db)
  assert.throws(()=>seed(db,{expectedOwner:'other-owner'}))
  assert.throws(()=>seed(db,{failAt:35}),/synthetic interruption/)
  assert.deepEqual(snapshot(db),before)
  assert.throws(()=>seed(db,{revokedAt:plan.rows.length}),/synthetic owner revoked/)
  assert.deepEqual(snapshot(db),before)
  // Existing non-world metadata (even when no world/message exists) is not
  // permission to substitute a fresh graph. A prior role selector is enough.
  db.exec("INSERT INTO role_binding_state(singleton,revision,extensions_json) VALUES(1,1,'{}')")
  const existing=snapshot(db)
  assert.throws(()=>seed(db),/nonempty role_binding_state/)
  assert.deepEqual(snapshot(db),existing)
})

test('native fixed table and projection contract stays identical to the exact M5 plan',()=>{
  const java=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7DefaultPresetRehearsal.java',import.meta.url),'utf8')
  const empty=java.match(/EMPTY_TABLES = \(([\s\S]+?)\)\.split/)[1]
  assert.deepEqual([...empty.matchAll(/"([^"]*)"/g)].map(m=>m[1]).join('').trim().split(/ +/).sort(),[...seedEmptyTables].sort())
  const columns=java.match(/COLUMNS = Map.ofEntries\(([\s\S]+?)\);/)[1]
  assert.deepEqual(Object.fromEntries([...columns.matchAll(/Map.entry\("([^"]+)","([^"]+)"\)/g)].map(m=>[m[1],m[2]])),Object.fromEntries(presetTables.map(table=>[table,migrationInsertColumns[table]])))
  const counts=java.match(/COUNTS = Map.ofEntries\(([\s\S]+?)\);/)[1]
  assert.deepEqual(Object.fromEntries([...counts.matchAll(/Map.entry\("([^"]+)",([0-9]+)\)/g)].map(m=>[m[1],Number(m[2])])),presetCounts)
})

test('preset mutation is admitted only by the first-generation signed native host; generic writer remains closed',()=>{
  const java=path=>readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/'+path,import.meta.url),'utf8')
  const host=java('KanataP7OrdinaryNativeReadHost.java')
  assert.match(host,/Kind\.INSPECT_DEFAULT_PRESET[\s\S]*?freshSession==null\|\|!exactlyOneReplySession\(\)[\s\S]*?freshSession\.execute\(request\)/)
  const command=java('KanataP7NativeChatCommand.java')
  assert.match(command,/static boolean isWriting\(Request r\)\{return r!=null&&\(r.kind==Kind.SEND_MESSAGE\|\|isDirectoryMutation\(r\)\);\}/)
  const durable=java('KanataDurableTxControl.java')
  const ordinary=durable.slice(durable.indexOf('static final class OrdinaryActiveConversationSession'),durable.indexOf('// Advisory only. Actual command admission'))
  assert.match(ordinary,/Kind\.INITIALIZE_DEFAULT_PRESET/)
  for(const cls of ['MigratedConversationSession','RotatedConversationSession','FreshRestoredConversationSession']){
    const at=durable.indexOf('static final class '+cls)
    assert.ok(at>=0)
    const whitelist=durable.slice(at,durable.indexOf('static final class OrdinaryActiveConversationSession',at))
    assert.doesNotMatch(whitelist, /command\.kind\(\)!=KanataP7NativeChatCommand\.Kind\.INITIALIZE_DEFAULT_PRESET/)
  }
})

test('app and signed companion generate byte-identical bounded canonical preset material with dynamic owner slots',async()=>{
  const {mkdtemp,readFile,rm}=await import('node:fs/promises')
  const {tmpdir}=await import('node:os')
  const {join}=await import('node:path')
  const {execFile}=await import('node:child_process')
  const {promisify}=await import('node:util')
  const root=await mkdtemp(join(tmpdir(),'p7-app-preset-'))
  try{
    const dirs=[join(root,'app'),join(root,'companion')]
    for(const dir of dirs)await promisify(execFile)(process.execPath,['scripts/build-kanata-p7-preset-fixture.mjs',dir])
    const [own,companion]=await Promise.all(dirs.map(dir=>readFile(join(dir,'kanata-p7-default-preset-v1.json'))))
    assert.ok(own.length>0&&own.length<=256*1024)
    assert.deepEqual(own,companion)
    assert.deepEqual(JSON.parse(own.toString()),plan)
    assert.equal(own.toString().includes('preset-template-owner'),false)
    assert.equal(own.toString().includes(owner),false)
    assert.deepEqual(materializePresetRows(JSON.parse(own.toString()),owner,time,zone),actualPresetRows(owner,time,zone))
  }finally{await rm(root,{recursive:true,force:true})}
})
