import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { mkdtempSync,rmSync,readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { runInNewContext } from 'node:vm'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { SUMMARY_STATEMENTS } from '../scripts/kanata-native-summary-statements.mjs'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { createKanataSqliteDomains } from '../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { createKanataMessageRepository } from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { m2Fixture,m2FixtureCommands } from './helpers/kanataSqliteM2Fixture.js'
import { prepareKanataP7NativeSummaryFixture } from '../src/application/kanataP7NativeSummaryFixture.js'
import { settleKanataP7NativeSummary } from '../src/application/kanataP7NativeSummarySettlement.js'

for(const assetMode of [false,true])test('native summary settlement preserves originals, retries and reopens '+(assetMode?'exact asset':'direct computation'),async t=>{
  const dir=mkdtempSync(join(tmpdir(),'p7-summary-')),file=join(dir,'store.db')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  let id=0,now=1800000,live=true,revoke=false,trace=false
  const statements=new Map()
  const tools={id:()=>`p7-summary-${++id}`,clock:()=>now}
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({
        async query(sql,args=[]){if(trace)statements.set(sql,"query");return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){if(trace)statements.set(sql,/^CREATE|^DROP/.test(sql)?"ddl":"write");const affectedRows=Number(db.prepare(sql).run(...args).changes);if(revoke)live=false;return {affectedRows}},
      })
      db.exec('COMMIT');return result
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=m2Fixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
  const root=fixture.messages[0],worldId=root.worldId,conversationId=root.conversationId
  const instanceId=fixture.instances.find(i=>i.worldId===worldId).id
  const messages=createKanataMessageRepository(operation,tools),domains=createKanataSqliteDomains(operation,tools)
  // New exact source; no inherited sensitive provenance or prior reply.
  const source={...root,id:'p7-summary-source',revision:1,content:'不改变的原始聊天',lifeSources:[],deleted:false}
  delete source.replyToMessageId;delete source.replyToRevision
  await messages.insert(source)
  const taskId='p7-summary-task',priorId='p7-summary-prior'
  const binding={worldId,conversationId,instanceId,taskId,priorId,sourceId:source.id,sourceRevision:1}
  const assertOwner=()=>{if(!live)throw Error('expired-owner')}
  const snapshot=()=>JSON.stringify(['messages','memories','memory_sources','memory_links'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  let asset,catalog
  if(assetMode){
    execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
    execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
    asset=readFileSync(join(dir,'kanata-sqlite-native-summary.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
    assert.deepEqual(JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-summary-statements.json'),'utf8')),SUMMARY_STATEMENTS)
    for(const [id,mode] of Object.entries(SUMMARY_STATEMENTS)){
      assert.equal(catalog[id]?.mode,mode);assert.equal(catalog[id]?.phase,'business')
    }
  }
  async function invoke(fields){
    const scope={...fields,now,operationKey:'c0e333f2-1c0e-4a24-9294-'+String(++id).padStart(12,'0')}
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('summary asset timeout')),4000)
        const ok=value=>JSON.stringify({ok:true,value})
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=SUMMARY_STATEMENTS[req.id]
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
        runInNewContext(asset,{window:{P7SummaryFixture:bridge},TextEncoder,TextDecoder})
      })
      if(result.op!=='finish')throw Error(result.code)
      db.exec('COMMIT');return result.receipt
    }catch(e){db.exec('ROLLBACK');throw e}
  }
  const claim=async seed=>{trace=true;try{
    const task=assetMode?await invoke({mode:'summary-fixture-prepare',binding,seed}):await prepareKanataP7NativeSummaryFixture({binding,seed,operation,tools,assertOwner})
    return {worldId,conversationId,instanceId,taskId,attempt:task.attempt,leaseUntil:task.leaseUntil}
  }finally{trace=false}}
  let pin=await claim(true)
  const initial=snapshot()
  const settle=async(response,p=pin)=>{trace=true;try{return assetMode?await invoke({mode:'summary-fixture-settle',pin:p,response}):await settleKanataP7NativeSummary({pin:p,response,operation,tools,assertOwner})}finally{trace=false}}
  for(const [response,code] of [['{bad','INVALID_MEMORY_RESPONSE'],[null,'MEMORY_GENERATION_FAILED'],['{"summary":" "}','INVALID_MEMORY_CONTENT'],['x'.repeat(64001),'MEMORY_RESPONSE_TOO_LARGE']]){
    assert.deepEqual(await settle(response),{taskId,attempt:pin.attempt,state:'failed',errorCode:code})
    assert.equal(snapshot(),initial)
    const expired=pin;now++;pin=await claim(false)
    await assert.rejects(settle('{"summary":"迟到结果"}',expired),/P7_SUMMARY_SETTLEMENT_REFUSED/)
  }
  await assert.rejects(settle('{"summary":"跨角色"}',{...pin,instanceId:'not-owner'}),/P7_SUMMARY_SETTLEMENT_REFUSED/)
  revoke=true
  await assert.rejects(settle('{"summary":"有效但已撤权"}'),/expired-owner|P7_SUMMARY_NATIVE_REFUSED/)
  revoke=false;live=true;assert.equal(snapshot(),initial)
  assert.equal((await domains.autonomy.taskHeader(worldId,taskId)).state,'running')
  const receipt=await settle('{"summary":"保留原文的新摘要"}')
  assert.equal(receipt.state,'succeeded')
  const result=(await domains.autonomy.taskResults(worldId,taskId,'memories')).ids
  assert.equal(result.length,1)
  assert.deepEqual(Object.fromEntries([...statements].map(([sql,mode])=>[sha256Text(sql),mode])),SUMMARY_STATEMENTS)
  db.close();db=new DatabaseSync(file);db.exec('PRAGMA foreign_keys=ON')
  assert.equal(db.prepare('SELECT content FROM messages WHERE id=?').get(source.id).content,source.content)
  assert.deepEqual(Object.values(db.prepare('SELECT status,content FROM memories WHERE id=?').get('p7-summary-prior')),['active','之前有效的摘要'])
  assert.deepEqual(Object.values(db.prepare('SELECT status,content,layer FROM memories WHERE id=?').get(result[0])),['active','保留原文的新摘要','L2'])
  assert.equal(db.prepare('SELECT count(*) AS n FROM memory_sources WHERE memory_id=? AND message_id=? AND message_revision=1').get(result[0],source.id).n,1)
})
