import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { reviseKanataP7NativeMessage } from '../src/application/kanataP7NativeMessageRevision.js'
import { m2Fixture, m2FixtureCommands, auditInspection, fixtureWrites } from './helpers/kanataSqliteM2Fixture.js'
import { reviseKanataMessage } from '../src/features/chat/experience/kanataEvents.js'

async function setup(t) {
  const db=new DatabaseSync(':memory:')
  t.after(()=>db.close())
  db.exec('PRAGMA foreign_keys=ON')
  let writes=0,failAt=0,transactions=0,live=true,revokeAt=0
  const tx={
    async query(sql,args=[]){return db.prepare(sql).all(...args)},
    async execute(sql,args=[]){
      if(++writes===failAt)throw Error('injected-write')
      const affectedRows=Number(db.prepare(sql).run(...args).changes)
      if(writes===revokeAt)live=false
      return {affectedRows}
    },
  }
  const operation={async transaction(action){
    ++transactions;db.exec('BEGIN IMMEDIATE')
    try{const result=await action(tx);db.exec('COMMIT');return result}catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation),{now:()=>1200})
  const fixture=m2Fixture()
  await operation.transaction(async tr=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tr.execute(sql,parameters)})
  const root=fixture.messages[0]
  const pinnedScope={worldId:root.worldId,conversationId:root.conversationId}
  const request={...pinnedScope,messageId:root.id,expectedRevision:root.revision,content:'合成历史修订',deleted:false}
  let seq=0
  const input={pinnedScope,operation,request,assertOwner(){if(!live)throw Error('expired-owner')},tools:{id:()=>`native-revision-${++seq}`,clock:()=>1300}}
  const snapshot=()=>JSON.stringify(fixture.worlds.map(w=>[db.prepare('SELECT * FROM messages WHERE world_id=? ORDER BY id').all(w.id),...Object.values(auditInspection).map(sql=>db.prepare(sql).all(w.id))]))
  return {db,fixture,root,input,snapshot,tx,get transactions(){return transactions},get writes(){return writes},
    faults({at=0,revoke=0}={}){writes=0;failAt=at;revokeAt=revoke;live=true}}
}

test('signed revision computation reuses complete dependency and audit transaction; edit then stale replay and delete',async t=>{
  const h=await setup(t), {input,root,db,fixture}=h
  const other=fixture.worlds.find(w=>w.id!==root.worldId)
  const otherBefore=JSON.stringify(Object.values(auditInspection).map(sql=>db.prepare(sql).all(other.id)))
  const expected=reviseKanataMessage(fixture,root.id,root.revision,{content:input.request.content,deleted:false},{id:(()=>{let n=0;return()=>`oracle-${++n}`})(),clock:()=>1300})
  const receipt=await reviseKanataP7NativeMessage(input)
  assert.deepEqual(receipt,{id:root.id,revision:root.revision+1,deleted:false})
  const actual=db.prepare('SELECT id,revision,content,status FROM messages WHERE world_id=? ORDER BY id').all(root.worldId)
  for(const row of actual){const e=expected.messages.find(m=>m.id===row.id);assert.deepEqual([row.revision,row.content,row.status],[e.revision,e.content,e.status])}
  for(const row of db.prepare(auditInspection.eventRows).all(root.worldId)){const e=expected.events.find(x=>x.id===row.id);assert.deepEqual([row.status,row.revision],[e.status,e.revision])}
  for(const row of db.prepare(auditInspection.memories).all(root.worldId)){const e=expected.memories.find(x=>x.id===row.id);assert.deepEqual([row.status,row.revision],[e.status,e.revision])}
  for(const row of db.prepare(auditInspection.tasks).all(root.worldId)){const e=expected.tasks.find(x=>x.id===row.id);assert.deepEqual([row.state,row.lease_until,row.error_code],[e.state,e.leaseUntil,e.errorCode])}
  for(const row of db.prepare(auditInspection.instances).all(root.worldId)){const e=expected.instances.find(x=>x.id===row.id);assert.deepEqual([row.mood,row.revision],[e.state.mood,e.revision])}
  for(const row of db.prepare(auditInspection.relationships).all(root.worldId)){const e=expected.relationships.find(x=>x.id===row.id);assert.deepEqual([row.trust,row.revision],[e.dimensions.trust,e.revision])}
  const after=h.snapshot()
  await assert.rejects(reviseKanataP7NativeMessage(input),/REVISION_CONFLICT/)
  assert.equal(h.snapshot(),after)
  const deleted=await reviseKanataP7NativeMessage({...input,request:{...input.request,expectedRevision:receipt.revision,deleted:true,content:''}})
  assert.deepEqual(deleted,{id:root.id,revision:receipt.revision+1,deleted:true})
  const row=db.prepare('SELECT deleted,content FROM messages WHERE id=?').get(root.id)
  assert.equal(row.deleted,1);assert.equal(row.content,'（已删除的原始记录）')
  for(const row of db.prepare("SELECT previous_json,next_json FROM message_audits WHERE message_id=?").all(root.id)){
    for(const value of Object.values(row)){assert.equal(JSON.parse(value).content,'（已删除的原始记录）');assert.equal(JSON.parse(value).deleted,true)}
  }
  assert.equal(JSON.stringify(Object.values(auditInspection).map(sql=>db.prepare(sql).all(other.id))),otherBefore)
})

test('scope mismatch, malformed edit, extra authority fields refuse before opening transaction',async t=>{
  const h=await setup(t),{input}=h,before=h.snapshot(),count=h.transactions
  for(const change of [{worldId:'other-world'},{conversationId:'other-conv'},{expectedRevision:Number.MAX_SAFE_INTEGER},{content:' '},{deleted:true,content:'keep'},{sessionToken:'untrusted'},{messageId:'../bad'}]){
    await assert.rejects(reviseKanataP7NativeMessage({...input,request:{...input.request,...change}}),/P7_MESSAGE_REVISION_REFUSED/)
  }
  assert.equal(h.transactions,count);assert.equal(h.snapshot(),before)
})

test('uncertain dependency, every write fault and mid-transaction revocation roll back all affected rows',async t=>{
  const h=await setup(t),{input}=h
  await h.tx.execute(fixtureWrites.event,[null,'note','{}','event-independent'])
  const uncertain=h.snapshot()
  await assert.rejects(reviseKanataP7NativeMessage(input),/EVENT_DEPENDENCY_UNCERTAIN/)
  assert.equal(h.snapshot(),uncertain)
  await h.tx.execute(fixtureWrites.event,['explicit','note','{}','event-independent'])
  const original=h.snapshot()
  for(let at=1;at<60;at++){
    h.faults({at})
    try{await reviseKanataP7NativeMessage(input);assert(at>1);return}
    catch(e){assert.match(e.message,/injected-write/);assert.equal(h.snapshot(),original)}
    h.faults({revoke:at})
    await assert.rejects(reviseKanataP7NativeMessage(input),/expired-owner/)
    assert.equal(h.snapshot(),original)
  }
  assert.fail('revision exceeded expected bounded fixture write count')
})

test('exact detached revision asset uses only fixed business catalog IDs, expires atomically and rejects mismatched scope',async t=>{
  const {mkdtempSync,readFileSync,rmSync}=await import('node:fs')
  const {tmpdir}=await import('node:os')
  const {join}=await import('node:path')
  const {execFileSync}=await import('node:child_process')
  const {runInNewContext}=await import('node:vm')
  const dir=mkdtempSync(join(tmpdir(),'p7-revision-asset-'));t.after(()=>rmSync(dir,{recursive:true,force:true}))
  execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
  execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
  const asset=readFileSync(join(dir,'kanata-sqlite-native-revision.js'),'utf8')
  const allowed=JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-revision-statements.json'),'utf8'))
  const catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
  for(const [id,mode] of Object.entries(allowed)){
    assert.equal(catalog[id]?.mode,mode);assert.equal(catalog[id]?.phase,'business')
  }
  assert.equal(Object.values(allowed).filter(m=>m==='ddl').length,1)
  const h=await setup(t),{db,input}=h
  const pinned={mode:'message-revision-rehearsal',scope:input.pinnedScope,request:input.request,
    operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b71e',now:1300}
  async function invoke(scope,revoke=false){
    const ops=[],ids=[];let live=true
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('revision asset timeout')),4000)
        const ok=value=>JSON.stringify({ok:true,value})
        const bridge={invoke(raw){
          const req=JSON.parse(raw);ops.push(req.op)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='fail'||req.op==='finish'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=allowed[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length);ids.push(req.id)
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute');assert.ok(mode==='ddl'||mode==='write')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            const affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes)
            if(revoke)live=false
            return ok({affectedRows})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        runInNewContext(asset,{window:{P7MessageRevisionFixture:bridge},TextEncoder,TextDecoder})
      })
      db.exec(result.op==='finish'?'COMMIT':'ROLLBACK')
      return {result,ops,ids}
    }catch(e){db.exec('ROLLBACK');throw e}
  }
  const before=h.snapshot()
  const wrong=await invoke({...pinned,scope:{...pinned.scope,worldId:'other-world'}})
  assert.equal(wrong.result.op,'fail');assert.equal(wrong.ids.length,0);assert.equal(h.snapshot(),before)
  const revoked=await invoke(pinned,true)
  assert.equal(revoked.result.op,'fail');assert.equal(h.snapshot(),before)
  const completed=await invoke(pinned)
  assert.deepEqual(completed.result.receipt,{id:input.request.messageId,revision:input.request.expectedRevision+1,deleted:false})
  assert.ok(completed.ids.length>20)
  const stale=await invoke(pinned)
  assert.equal(stale.result.code,'KANATA_MESSAGE_REVISION_CONFLICT')
  const deleted=await invoke({...pinned,operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b71f',
    request:{...pinned.request,content:'',deleted:true,expectedRevision:completed.result.receipt.revision}})
  assert.equal(deleted.result.receipt.deleted,true)
  assert.equal(db.prepare('SELECT content FROM messages WHERE id=?').get(input.request.messageId).content,'（已删除的原始记录）')
})
