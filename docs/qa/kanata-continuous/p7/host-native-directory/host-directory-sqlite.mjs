import assert from 'node:assert/strict'
import { readFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawn, execFileSync } from 'node:child_process'
import { createInterface } from 'node:readline'
import { DatabaseSync } from 'node:sqlite'
import { createHash } from 'node:crypto'
import { migrateKanataSchema } from '../../../../../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../../../../../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { m2Fixture,m2FixtureCommands } from '../../../../../tests/helpers/kanataSqliteM2Fixture.js'
const root=fileURLToPath(new URL('../../../../../android/app/src/main/java/com/yubin/formyself/',import.meta.url))
const classes=mkdtempSync(join(tmpdir(),'p7-directory-'))
process.once('exit',()=>rmSync(classes,{recursive:true,force:true}))
const src=readFileSync(join(root,'KanataP7NativeDirectoryEdit.java'),'utf8')
const sql=Object.fromEntries([...src.matchAll(/([A-Z_]+)\("([^"]+)", (true|false), (\d+)\)/g)].map(([,key,statement])=>[key,statement]))
assert.equal(Object.keys(sql).length,8)
const catalogPath=fileURLToPath(new URL('../../../../../scripts/build-kanata-sqlite-catalog.mjs',import.meta.url))
execFileSync(process.execPath,[catalogPath,classes],{stdio:'inherit'})
const catalog=JSON.parse(readFileSync(join(classes,'kanata-sqlite-catalog.json'),'utf8'))
for(const [key,statement] of Object.entries(sql)){
  const entry=catalog.statements[createHash('sha256').update(statement).digest('hex')]
  assert.deepEqual(entry,{mode:key.endsWith('_READ')?'query':'write',phase:'business',sql:statement,arity:(statement.match(/\?/g)||[]).length})
}
execFileSync('java',['-m','jdk.compiler/com.sun.tools.javac.Main','-d',classes,
  join(root,'KanataP7NativeDirectoryEdit.java'),join(root,'KanataP7NativeChatCommand.java'),fileURLToPath(new URL('./DirectoryHarness.java',import.meta.url))],{stdio:'inherit'})
const db=new DatabaseSync(':memory:')
db.exec('PRAGMA foreign_keys=ON')
const operation={async transaction(work){db.exec('BEGIN IMMEDIATE');try{const out=await work({
  async query(sql,parameters=[]){return db.prepare(sql).all(...parameters)},
  async execute(sql,parameters=[]){return {affectedRows:Number(db.prepare(sql).run(...parameters).changes)}}
});db.exec('COMMIT');return out}catch(e){db.exec('ROLLBACK');throw e}}}
await migrateKanataSchema(kanataSchemaAdapter(operation))
const fixture=m2Fixture()
await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
const conversation=fixture.conversations.find(c=>c.type==='private'), world=fixture.worlds.find(w=>w.id===conversation.worldId)
const other=fixture.worlds.find(w=>w.id!==world.id)
const enc=v=>typeof v==='number'||typeof v==='bigint'?'i'+v:'s'+Buffer.from(String(v)).toString('base64')
const dec=v=>v.startsWith('i')?Number(v.slice(1)):Buffer.from(v.slice(1),'base64').toString()
const row=(table,id)=>({...db.prepare('SELECT * FROM '+table+' WHERE id=?').get(id)})
const data=()=>['worlds','world_identities','conversations','conversation_participants','messages','entity_ids','participants'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all())
async function rename({kind='WORLD',w=world.id,c='-',revision=world.revision,title='新名称',refuseGuard=0,failRead=false,failWrite=null}={}){
 db.exec('BEGIN IMMEDIATE')
 const p=spawn('java',['-cp',classes,'com.yubin.formyself.DirectoryHarness',kind,w,c,String(revision),title],{stdio:['pipe','pipe','inherit']})
 let result='',guards=0,reads=0
 try{
  for await(const line of createInterface({input:p.stdout})){
    const [mode,key,...args]=line.split('\t')
    if(mode==='G'){p.stdin.write(++guards===refuseGuard?'N\n':'Y\n');continue}
    if(mode==='OK'||mode==='REFUSED'){result=line;break}
    try{
      assert.ok(sql[key])
      if(mode==='W'&&key===failWrite)throw Error('injected write failure')
      if(mode==='W')p.stdin.write(String(db.prepare(sql[key]).run(...args.map(dec)).changes)+'\n')
      else if(mode==='Q'){
        if(++reads===2&&failRead)throw Error('injected readback failure')
        const rows=db.prepare(sql[key]).all(...args.map(dec));assert.ok(rows.length<=1)
        p.stdin.write(rows.length?'R\t'+Object.entries(rows[0]).flatMap(([k,v])=>[k,enc(v)]).join('\t')+'\n':'N\n')
      }else throw Error('unexpected')
    }catch{p.stdin.write('E\n')}
  }
  db.exec(result.startsWith('OK\t')?'COMMIT':'ROLLBACK');return result
 }catch(e){db.exec('ROLLBACK');throw e}finally{p.stdin.end();p.kill()}
}
const oldWorld=row('worlds',world.id),oldConversation=row('conversations',conversation.id),before=data()
assert.match(await rename(),/^OK/)
assert.deepEqual(row('worlds',world.id),{...oldWorld,name:'新名称',revision:oldWorld.revision+1})
assert.deepEqual(data().slice(1),before.slice(1))
const snapshot=data()
assert.equal(await rename({title:'旧修订'}),'REFUSED')
assert.equal(await rename({revision:oldWorld.revision+1}), 'REFUSED')
assert.equal(await rename({revision:oldWorld.revision+1,title:'   '}),'REFUSED')
assert.equal(await rename({revision:oldWorld.revision+1,title:'提交前撤销',refuseGuard:3}),'REFUSED')
assert.equal(await rename({revision:oldWorld.revision+1,title:'读回失败',failRead:true}),'REFUSED')
assert.deepEqual(data(),snapshot)
assert.equal(await rename({kind:'CONVERSATION',w:other.id,c:conversation.id,revision:conversation.revision}),'REFUSED')
assert.match(await rename({kind:'CONVERSATION',c:conversation.id,revision:conversation.revision,title:'新会话'}),/^OK/)
assert.deepEqual(row('conversations',conversation.id),{...oldConversation,title:'新会话',revision:oldConversation.revision+1})
assert.deepEqual(data().slice(3),snapshot.slice(3))
db.prepare('UPDATE worlds SET archived=1 WHERE id=?').run(world.id)
const archived=data()
assert.equal(await rename({revision:oldWorld.revision+1,title:'不应修改'}),'REFUSED')
assert.equal(await rename({kind:'CONVERSATION',c:conversation.id,revision:oldConversation.revision+1,title:'不应修改'}),'REFUSED')
assert.deepEqual(data(),archived)
assert.equal(db.prepare('PRAGMA foreign_key_check').all().length,0)
const newWorld='02000000-0000-4000-8000-000000000001',newIdentity='02000000-0000-4000-8000-000000000002'
const create={kind:'CREATE',w:newWorld,c:newIdentity,revision:1735080000000,title:'独立空白世界'}
const beforeCreate=data()
assert.equal(await rename({...create,failWrite:'IDENTITY_INSERT'}),'REFUSED')
assert.equal(await rename({...create,refuseGuard:5}),'REFUSED')
assert.equal(await rename({...create,failRead:true}),'REFUSED')
assert.equal(await rename({...create,c:newWorld}),'REFUSED')
assert.deepEqual(data(),beforeCreate)
assert.match(await rename(create),/^OK/)
const newRow=row('worlds',newWorld), newIdentityRow=row('world_identities',newIdentity)
assert.deepEqual(newRow,{id:newWorld,name:create.title,rules:'',revision:1,time_zone:'UTC',created_at:create.revision,last_simulated_at:create.revision,
  autonomy_enabled:0,proactive_enabled:0,notifications_enabled:0,default_chat_mode:'daily',archived:0,identity_id:newIdentity,extensions_json:'{}'})
assert.deepEqual(newIdentityRow,{id:newIdentity,world_id:newWorld,user_id:db.prepare('SELECT user_id FROM dataset_metadata WHERE singleton=1').get().user_id,
  display_name:'旅人',background:'',revision:1,extensions_json:'{}'})
assert.deepEqual({...db.prepare('SELECT * FROM participants WHERE world_id=?').get(newWorld)},{world_id:newWorld,id:newIdentity,kind:'user',identity_id:newIdentity,instance_id:null})
assert.equal(db.prepare('SELECT count(*) n FROM entity_ids WHERE id IN (?,?)').get(newWorld,newIdentity).n,2)
assert.equal(db.prepare('SELECT count(*) n FROM conversations WHERE world_id=?').get(newWorld).n,0)
const afterCreate=data()
assert.deepEqual(afterCreate[2],beforeCreate[2]);assert.deepEqual(afterCreate[3],beforeCreate[3]);assert.deepEqual(afterCreate[4],beforeCreate[4])
assert.equal(await rename(create),'REFUSED')
assert.deepEqual(data(),afterCreate)
assert.equal(db.prepare('PRAGMA foreign_key_check').all().length,0)
console.log('PASS world creation: exact default fields, actual owner, identity/participant/registry and rollback on partial write, guard or readback')
console.log('PASS real schema: world/room CAS, no-op/stale/cross-world/archive refusal, guard/readback rollback, exact other fields and FK')
db.close()
