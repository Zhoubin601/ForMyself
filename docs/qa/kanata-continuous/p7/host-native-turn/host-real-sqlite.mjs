import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { spawn, execFileSync } from 'node:child_process'
import { createInterface } from 'node:readline'
import { DatabaseSync } from 'node:sqlite'
import { migrateKanataSchema } from '../../../../../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../../../../../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { m2Fixture,m2FixtureCommands } from '../../../../../tests/helpers/kanataSqliteM2Fixture.js'
import { conversationQueries as c,messageQueries as m,messageWrites as w } from '../../../../../src/features/chat/storage/sqlite/kanataRepositorySql.js'
import { deferredReplyQueries as d,deferredReplyWrites as dw } from '../../../../../src/features/chat/storage/sqlite/kanataDeferredReplySql.js'
import { worldQueries } from '../../../../../src/features/chat/storage/sqlite/kanataWorldRepository.js'
const sql={CONVERSATION:c.get,STATE:m.state,LATEST:m.latestState,IDENTITY:m.identity,WORLD:worldQueries[0],WORLD_IDENTITY:worldQueries[1],INSERT:w.insert,PENDING:d.pending,PRIOR:d.prior,CANCEL:dw.cancel,SUPERSEDED:dw.superseded,CREATE:dw.create,SOURCE:dw.source,RESCHEDULE:dw.reschedule}
const nativeRoot=fileURLToPath(new URL('../../../../../android/app/src/main/java/com/yubin/formyself/',import.meta.url))
const java=readFileSync(join(nativeRoot,'KanataP7NativeTurnWrite.java'),'utf8')
const classes=mkdtempSync(join(tmpdir(),'p7-native-turn-'))
process.once('exit',()=>rmSync(classes,{recursive:true,force:true}))
execFileSync('java',['-m','jdk.compiler/com.sun.tools.javac.Main','-d',classes,join(nativeRoot,'KanataP7NativeTurnWrite.java'),join(nativeRoot,'KanataP7NativeChatCommand.java'),fileURLToPath(new URL('./TurnHarness.java',import.meta.url))],{stdio:'inherit'})
for(const [key,s] of Object.entries(sql)){
  const hash=createHash('sha256').update(s).digest('hex')
  const arity=(s.match(/'(?:''|[^'])*'|"(?:""|[^"])*"|\?/g)??[]).filter(x=>x==='?').length
  assert.ok(java.includes(`${key}("${hash}", ${/^(INSERT|CANCEL|SUPERSEDED|CREATE|SOURCE|RESCHEDULE)$/.test(key)}, ${arity})`), key)
}
const db=new DatabaseSync(':memory:')
db.exec('PRAGMA foreign_keys=ON')
const operation={async transaction(work){db.exec('BEGIN IMMEDIATE');try{const out=await work({
  async query(sql,parameters=[]){return db.prepare(sql).all(...parameters)},
  async execute(sql,parameters=[]){return {affectedRows:Number(db.prepare(sql).run(...parameters).changes)}}
});db.exec('COMMIT');return out}catch(e){db.exec('ROLLBACK');throw e}}}
await migrateKanataSchema(kanataSchemaAdapter(operation))
const fixture=m2Fixture()
await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
const conv=fixture.conversations[0]
const world=fixture.worlds.find(w=>w.id===conv.worldId)
const identity=fixture.identities.find(i=>i.worldId===world.id)
const rowCount=id=>db.prepare('SELECT count(*) n FROM messages WHERE id=?').get(id).n
const pending=()=>db.prepare("SELECT id,state,deferred_message_id FROM background_tasks WHERE world_id=? AND conversation_id=? AND kind='reply' AND deferred_message_id IS NOT NULL ORDER BY id").all(world.id,conv.id).map(r=>({...r}))
const enc=v=>v===null?'n':typeof v==='number'||typeof v==='bigint'?'i'+v:'s'+Buffer.from(String(v)).toString('base64')
const dec=v=>v==='n'?null:v.startsWith('i')?Number(v.slice(1)):Buffer.from(v.slice(1),'base64').toString()
async function turn({id='p7-turn-one',revision=1,retry=false,time=2000,task='-',conversationRevision=conv.revision,sender=identity.id,name=identity.displayName,scope=world.id,failOn='',refuseGuard=0}={}){
 db.exec('BEGIN IMMEDIATE')
 const p=spawn('java',['-cp',classes,'com.yubin.formyself.TurnHarness',scope,conv.id,String(conversationRevision),sender,name,id,String(revision),String(retry),String(time),task],{stdio:['pipe','pipe','inherit']})
 let result='',guards=0
 try {
  for await(const line of createInterface({input:p.stdout})){
    const [mode,key,...args]=line.split('\t')
    if(mode==='G'){p.stdin.write(++guards===refuseGuard?'N\n':'Y\n');continue}
    if(mode==='OK'||mode==='REFUSED'){result=line;break}
    try{
      const stmt=sql[key];assert.ok(stmt)
      if(key===failOn)throw Error('injected')
      if(mode==='W')p.stdin.write(String(db.prepare(stmt).run(...args.map(dec)).changes)+'\n')
      else if(mode==='Q'){
        const rows=db.prepare(stmt).all(...args.map(dec));assert.ok(rows.length<=1)
        p.stdin.write(rows.length?'R\t'+Object.entries(rows[0]).flatMap(([k,v])=>[k,enc(v)]).join('\t')+'\n':'N\n')
      }else throw Error('unexpected')
    }catch(e){p.stdin.write('E\n')}
  }
  if(result.startsWith('OK\t'))db.exec('COMMIT');else db.exec('ROLLBACK')
  return result
 }catch(e){db.exec('ROLLBACK');throw e}finally{p.stdin.end();p.kill()}
}
assert.match(await turn({id:'p7-turn-one',task:'p7-defer-one'}),/^OK/)
assert.equal(rowCount('p7-turn-one'),1)
assert.equal(pending()[0].id,'p7-defer-one')
assert.equal(db.prepare('SELECT count(*) n FROM task_sources WHERE task_id=?').get('p7-defer-one').n,1)
console.log('PASS new turn + deferred link')
assert.equal(await turn({id:'p7-turn-one',time:3000,task:'p7-dupe'}),'REFUSED')
assert.equal(rowCount('p7-turn-one'),1)
console.log('PASS duplicate ID refuses without a second write')
assert.equal(await turn({id:'p7-turn-two',time:3000,task:'p7-defer-two',failOn:'SOURCE'}),'REFUSED')
assert.equal(rowCount('p7-turn-two'),0)
assert.deepEqual(pending(),[{id:'p7-defer-one',state:'pending',deferred_message_id:'p7-turn-one'}])
console.log('PASS link failure rolls back message and old reply cancellation')
assert.equal(await turn({id:'p7-turn-two',time:3000,task:'p7-defer-two',refuseGuard:5}),'REFUSED')
assert.equal(rowCount('p7-turn-two'),0)
assert.deepEqual(pending(),[{id:'p7-defer-one',state:'pending',deferred_message_id:'p7-turn-one'}])
console.log('PASS precommit guard refusal rolls back all changes')
assert.equal(await turn({id:'p7-turn-two',time:3000,conversationRevision:conv.revision+1}),'REFUSED')
assert.equal(await turn({id:'p7-turn-two',time:3000,sender:'wrong-owner'}),'REFUSED')
assert.equal(await turn({id:'p7-turn-two',time:3000,scope:fixture.worlds.find(w=>w.id!==world.id).id}),'REFUSED')
assert.equal(rowCount('p7-turn-two'),0)
console.log('PASS stale conversation, wrong sender and cross-world refusal')
db.prepare("UPDATE background_tasks SET state='failed' WHERE id=?").run('p7-defer-one')
assert.match(await turn({id:'p7-turn-one',retry:true,task:'p7-defer-retry'}),/^OK/)
assert.equal(pending()[0].state,'pending')
assert.equal(pending().length,1)
assert.equal(rowCount('p7-turn-one'),1)
console.log('PASS retry reuses message and original deferred task')
assert.match(await turn({id:'p7-turn-two',time:3000}),/^OK/)
assert.equal(rowCount('p7-turn-two'),1)
assert.equal(pending()[0].state,'cancelled')
assert.equal(await turn({id:'p7-turn-one',retry:true}), 'REFUSED')
console.log('PASS immediate turn cancels old pending; stale retry refused')
db.close()
