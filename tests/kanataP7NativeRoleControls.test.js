import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {runInNewContext} from 'node:vm'
import {build} from 'esbuild'
import {execFileSync} from 'node:child_process'
import {mkdtempSync,readFileSync,rmSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {ROLE_CONTROL_STATEMENTS} from '../scripts/kanata-native-role-control-statements.mjs'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'
import {runKanataP7NativeRoleControls} from '../src/application/kanataP7NativeRoleControls.js'

const seen=new Map()
const temp=mkdtempSync(join(tmpdir(),'p7-native-role-controls-'))
execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',temp])
const catalog=JSON.parse(readFileSync(join(temp,'kanata-sqlite-catalog.json'),'utf8')).statements
rmSync(temp,{recursive:true,force:true})
const assetStatements=new Map(Object.entries(ROLE_CONTROL_STATEMENTS).map(([id,mode])=>{
  const entry=catalog[id];assert(entry&&entry.phase==='business'&&entry.mode===mode);return [id,{sql:entry.sql,mode:entry.mode,arity:entry.arity}]
}))
const bundle=await build({entryPoints:['src/application/kanataP7NativeRoleControlsAsset.js'],bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100'})
for(const assetMode of [false,true])test('native explicit role binding and grant controls retain exact actor, CAS, no-op and actual stale memory '+(assetMode?'asset':'direct'),async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  let seq=0,trace=false,live=true,expireOnWrite=false,failCommit=false
  const tools={id:()=>`p7-role-grant-${++seq}`,clock:()=>0}
  const runSql=(sql,args,mode)=>{
    const id=sha256Text(sql)
    if(trace){assert.equal(ROLE_CONTROL_STATEMENTS[id],mode);seen.set(id,mode)}
    if(mode==='query')return db.prepare(sql).all(...args)
    const affectedRows=Number(db.prepare(sql).run(...args).changes)
    if(expireOnWrite)live=false
    return {affectedRows}
  }
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const value=await action({async query(sql,args=[]){return runSql(sql,args,'query')},async execute(sql,args=[]){return runSql(sql,args,'write')}})
      if(failCommit)throw Error('COMMIT_FAILED');db.exec('COMMIT');return value
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const [first,second]=fixture.worlds,firstActor=fixture.instances.find(x=>x.worldId===first.id),secondActor=fixture.instances.find(x=>x.worldId===second.id)
  const a={worldId:first.id,instanceId:firstActor.id},b={worldId:second.id,instanceId:secondActor.id}
  const rows=(sql,args=[])=>db.prepare(sql).all(...args)
  const snapshot=()=>JSON.stringify(['role_binding_state','role_bindings','life_grants','memories','memory_life_sources','memory_links','domain_command_receipts'].map(table=>rows('SELECT * FROM '+table+' ORDER BY rowid')))
  const other=()=>JSON.stringify(['life_grants','memories','memory_life_sources','memory_links','messages'].map(table=>rows('SELECT * FROM '+table+' WHERE world_id=? ORDER BY rowid',[second.id])))
  const otherBefore=other(),before=snapshot(),assertOwner=()=>{if(!live)throw Error('EXPIRED')}
  async function direct(request){
    trace=true;try{return await runKanataP7NativeRoleControls({request,operation,assertOwner,tools})}finally{trace=false}
  }
  // For exact bundled JS we use the actual catalog built from the product
  // statements observed during the direct run, never renderer SQL strings.
  async function asset(request){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('asset timeout')),5000)
        const ok=value=>JSON.stringify({ok:true,value})
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok({key:'12345678-1234-4234-8234-'+String(++seq).padStart(12,'0'),request})
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=assetStatements.get(req.id)
            assert(entry&&entry.mode===(req.op==='execute'?'write':'query')&&entry.arity===req.args.length)
            seen.set(req.id,entry.mode)
            return ok(runSql(entry.sql,req.args,entry.mode))
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        runInNewContext(bundle.outputFiles[0].text,{window:{P7RoleControls:bridge},TextEncoder,TextDecoder})
      })
      if(result.op!=='finish')throw Error('P7_ROLE_CONTROL_REFUSED')
      if(failCommit)throw Error('COMMIT_FAILED');db.exec('COMMIT');return result.receipt
    }catch(e){db.exec('ROLLBACK');throw e}
  }
  const call=assetMode?asset:direct
  const choose={type:'binding',moduleId:'todo',bindingRevision:1,selection:a}
  await assert.rejects(call({...choose,bindingRevision:0}));assert.equal(snapshot(),before)
  expireOnWrite=true;await assert.rejects(call(choose));expireOnWrite=false;live=true;assert.equal(snapshot(),before)
  failCommit=true;await assert.rejects(call(choose));failCommit=false;assert.equal(snapshot(),before)
  const selected=await call(choose);assert.equal(selected.projection.bindingRevision,2);assert.equal(selected.projection.status,'ready')
  assert.equal(selected.projection.grantRevision,2)
  const revoke={type:'grant',moduleId:'todo',bindingRevision:2,grantRevision:2,actor:a,flags:{read:false,remember:true,share:false}}
  const beforeRevoke=snapshot(),oldMemory=rows('SELECT status,revision FROM memories WHERE id=?',['memory-one'])[0]
  await assert.rejects(call({...revoke,actor:b}));assert.equal(snapshot(),beforeRevoke)
  await assert.rejects(call({...revoke,grantRevision:1}));assert.equal(snapshot(),beforeRevoke)
  expireOnWrite=true;await assert.rejects(call(revoke));expireOnWrite=false;live=true;assert.equal(snapshot(),beforeRevoke)
  const revoked=await call(revoke);assert.equal(revoked.changed,true);assert.equal(revoked.projection.status,'permission-required');assert.equal(revoked.projection.grantRevision,3)
  const stale=rows('SELECT status,revision FROM memories WHERE id=?',['memory-one'])[0];assert.equal(stale.status,'stale');assert.equal(stale.revision,oldMemory.revision+1)
  const afterRevoke=snapshot(),noop=await call({...revoke,grantRevision:3});assert.equal(noop.changed,false);assert.equal(snapshot(),afterRevoke)
  await assert.rejects(call(revoke));assert.equal(snapshot(),afterRevoke)
  const none=await call({type:'binding',moduleId:'todo',bindingRevision:2,selection:'none'});assert.equal(none.projection.status,'unselected')
  await assert.rejects(call({...revoke,bindingRevision:3,grantRevision:3}))
  const inherited=await call({type:'binding',moduleId:'todo',bindingRevision:3,selection:'inherit'});assert.equal(inherited.projection.source,'global')
  assert.equal(other(),otherBefore)
  const swapped=await call({type:'binding',moduleId:'todo',bindingRevision:4,selection:b});assert.equal(swapped.projection.role.worldId,b.worldId);assert.equal(swapped.projection.status,'permission-required')
  const otherGrant=await call({type:'grant',moduleId:'todo',bindingRevision:5,grantRevision:0,actor:b,flags:{read:true,remember:false,share:false}})
  assert.equal(otherGrant.projection.status,'ready');assert.equal(otherGrant.projection.grantRevision,1)
  assert.equal(rows("SELECT can_read FROM life_grants WHERE world_id=? AND instance_id=? AND module_id='todo'",[first.id,firstActor.id])[0].can_read,0)
  assert.equal(rows('SELECT count(*) count FROM messages WHERE world_id=?',[second.id])[0].count,fixture.messages.filter(x=>x.worldId===second.id).length)
  // A truly empty role binding state is created with CAS zero in the same native transaction.
  db.exec('DELETE FROM role_bindings; DELETE FROM role_binding_state')
  const firstSelection=await call({type:'binding',moduleId:'weight',bindingRevision:0,selection:a})
  assert.equal(firstSelection.projection.bindingRevision,1);assert.equal(firstSelection.projection.role.instanceId,a.instanceId)
  assert.equal(firstSelection.projection.status,'permission-required')
  if(!assetMode)assert.deepEqual(Object.fromEntries([...seen].sort()),ROLE_CONTROL_STATEMENTS)
})
