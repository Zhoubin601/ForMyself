import assert from 'node:assert/strict'
import test from 'node:test'
import { DatabaseSync } from 'node:sqlite'
import { mkdtemp,readFile,rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { execFile } from 'node:child_process'
import { promisify } from 'node:util'
import { runInNewContext } from 'node:vm'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { m2Fixture, m2FixtureCommands } from './helpers/kanataSqliteM2Fixture.js'
import { createKanataMessageRepository } from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataSqliteDomains } from '../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { readKanataSqliteGroupReplyPlan } from '../src/application/kanataSqliteGroupReplyPlan.js'
import { readKanataSqliteReplyContext } from '../src/application/kanataSqliteReplyContext.js'
import { readKanataSqliteGroupRoleContext } from '../src/application/kanataSqliteGroupRoleContext.js'
import { commitKanataSqlitePreparedReply } from '../src/application/kanataSqliteReplyCommit.js'
import { createKanataDeferredReplyRepository } from '../src/features/chat/storage/sqlite/kanataDeferredReplyRepository.js'
import { deferredReplyWrites } from '../src/features/chat/storage/sqlite/kanataDeferredReplySql.js'
import { conversationWrites } from '../src/features/chat/storage/sqlite/kanataRepositorySql.js'
import { chatViewQueries } from '../src/features/chat/storage/sqlite/kanataChatViewRepository.js'
import { resolveKanataCharacter } from '../src/features/chat/domain/kanataManagementCore.js'

test('read-only group turn uses existing speaker selector and per-speaker context on real scoped SQLite',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  let readOnly=false
  const operation={async transaction(work){db.exec('BEGIN IMMEDIATE');try{
    const result=await work({
      async query(sql,args=[]){return db.prepare(sql).all(...args)},
      async execute(sql,args=[]){assert.equal(readOnly,false,'read-only plan must not write');return {affectedRows:Number(db.prepare(sql).run(...args).changes)}},
    });db.exec('COMMIT');return result
  }catch(e){db.exec('ROLLBACK');throw e}}}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=m2Fixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
  const group=fixture.conversations.find(c=>c.type==='group'),scope={worldId:group.worldId,conversationId:group.id}
  const world=fixture.worlds.find(w=>w.id===group.worldId),identity=fixture.identities.find(i=>i.worldId===group.worldId)
  const actors=fixture.instances.filter(i=>i.worldId===group.worldId&&group.participantIds.includes(i.id))
  assert.ok(actors.length>=2)
  const chosen=actors.slice(0,2),names=chosen.map(a=>resolveKanataCharacter(fixture,a.id).name)
  const source={id:'group-native-plan-source',...scope,role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content:names.map(name=>'@'+name).join(' ')+' 请发言',createdAt:900000,revision:1,status:'complete',turnId:'group-native-plan-turn',batchId:'group-native-plan-turn'}
  const tools={id:()=>{throw Error('unexpected generated ID')},clock:()=>0}
  const messages=createKanataMessageRepository(operation,tools),domains=createKanataSqliteDomains(operation,tools)
  await messages.insert(source)
  const before=db.prepare('SELECT * FROM messages ORDER BY id').all()
  readOnly=true;let checks=0
  const input={scope,source:{id:source.id,revision:1},conversationRevision:group.revision,messages,domains,assertOwner:()=>{checks++}}
  const plan=await readKanataSqliteGroupReplyPlan(input)
  assert.equal(plan.worldId,world.id);assert.equal(plan.conversationId,group.id);assert.equal(plan.sourceId,source.id)
  assert.equal(plan.maxSpeakers,2);assert.equal(plan.maxMessages,8)
  assert.deepEqual(new Set(plan.speakers),new Set(chosen.map(x=>x.id)));assert.equal(plan.speakers.length,2)
  assert.ok(/^[a-f0-9]{64}$/.test(plan.fingerprint));assert.equal(Object.isFrozen(plan.speakers),true)
  assert.equal((await readKanataSqliteGroupReplyPlan(input)).fingerprint,plan.fingerprint)
  // Execute the exact Android detached asset with its generated business catalog
  // against the same real SQLite fixture. Native-like scope is the only input.
  const dir=await mkdtemp(join(tmpdir(),'kanata-native-group-'));t.after(()=>rm(dir,{recursive:true,force:true}))
  await promisify(execFile)(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
  await promisify(execFile)(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
  const asset=await readFile(join(dir,'kanata-sqlite-native-reply.js'),'utf8')
  const catalog=JSON.parse(await readFile(join(dir,'kanata-sqlite-catalog.json'),'utf8'))
  const nativeScope={mode:'group-plan',...scope,sourceId:source.id,sourceRevision:1,conversationRevision:group.revision}
  async function runAsset(pinned,cutAt=Infinity,abortAfterFirst=false){
    let queries=0
    return new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>reject(Error('detached plan timeout')),3000)
      const bridge={invoke(raw){
        const req=JSON.parse(raw)
        const ok=value=>JSON.stringify({ok:true,value})
        try{
          if(req.op==='scope')return ok(pinned)
          if(req.op==='current')return ok(null)
          if(req.op==='query'){
            if(abortAfterFirst && db.prepare("SELECT count(*) AS n FROM messages WHERE reply_to_message_id=?").get(source.id).n===1)return '{"ok":false}'
            if(++queries===cutAt)return '{"ok":false}'
            const entry=catalog.statements[req.id]
            assert.ok(entry&&entry.phase==='business'&&entry.mode==='query'&&entry.arity===req.args.length)
            return ok(db.prepare(entry.sql).all(...req.args))
          }
          if(req.op==='execute'){
            assert.ok(['group-commit-fixture','group-role-commit'].includes(pinned.mode))
            const entry=catalog.statements[req.id]
            assert.ok(entry&&entry.phase==='business'&&(entry.mode==='write'||entry.mode==='ddl')&&entry.arity===req.args.length)
            return ok({affectedRows:Number(db.prepare(entry.sql).run(...req.args).changes)})
          }
          if(req.op==='finishGroupPlan'||req.op==='finishGroupBatch'||req.op==='finishGroupRole'||req.op==='finishGroupRoleCommit'||req.op==='fail'){
            clearTimeout(timer);resolve({req,queries});return ok(null)
          }
          throw Error('unexpected native operation '+req.op)
        }catch(e){clearTimeout(timer);reject(e);return '{"ok":false}'}
      }}
      runInNewContext(asset,{window:{P7ReplyContextFixture:bridge},crypto:globalThis.crypto,TextEncoder,TextDecoder})
    })
  }
  const detached=await runAsset(nativeScope)
  assert.equal(detached.req.op,'finishGroupPlan');assert.deepEqual(detached.req.plan,JSON.parse(JSON.stringify(plan)))
  assert.ok(detached.queries>0)
  const stale=await runAsset({...nativeScope,sourceRevision:2});assert.equal(stale.req.op,'fail')
  const revoked=await runAsset(nativeScope,3);assert.equal(revoked.req.op,'fail')

  for(const instanceId of plan.speakers){
    const context=await readKanataSqliteReplyContext({...input,instanceId,lifeReaders:{}})
    assert.ok(context.prompt.messages.some(m=>m.role==='user'&&m.content.includes('请发言')))
    assert.ok(context.provenance.history.some(h=>h.id===source.id&&h.revision===1))
  }
  assert.deepEqual(db.prepare('SELECT * FROM messages ORDER BY id').all(),before)
  await assert.rejects(readKanataSqliteGroupReplyPlan({...input,conversationRevision:group.revision+1}))
  await assert.rejects(readKanataSqliteGroupReplyPlan({...input,source:{id:source.id,revision:2}}))
  await assert.rejects(readKanataSqliteGroupReplyPlan({...input,scope:{...scope,worldId:fixture.worlds.find(w=>w.id!==group.worldId).id}}))
  let cut=0;await assert.rejects(readKanataSqliteGroupReplyPlan({...input,assertOwner:()=>{if(++cut===6)throw Error('owner revoked')}}),/owner revoked/)
  assert.ok(checks>20)
  assert.deepEqual(db.prepare('SELECT * FROM messages ORDER BY id').all(),before)
  // Exercise independently authorized per-role read/commit. Retain only native
  // plan + completed prefix; reject changed source, forged prefix and stale
  // role fingerprint before a write. Provider strings stand for test outputs.
  const groupRole={...nativeScope,mode:'group-role-prepare',groupPlan:plan,groupPrefix:[]}
  const r1=await runAsset(groupRole);assert.equal(r1.req.op,'finishGroupRole')
  assert.equal(r1.req.speakerId,plan.speakers[0])
  assert.ok(r1.req.messages.some(m=>m.role==='user'&&m.content.includes('请发言')))
  const roleCommit={...groupRole,mode:'group-role-commit',expectedFingerprint:r1.req.fingerprint,replySeed:'role-1',replyCreatedAt:900001,responseContent:'第一角色独立回复'}
  db.exec('BEGIN IMMEDIATE')
  const first=await runAsset(roleCommit);assert.equal(first.req.op,'finishGroupRoleCommit')
  const prefix=[{speakerId:first.req.speakerId,messageId:first.req.messageId}]
  const second=await runAsset({...groupRole,groupPrefix:prefix});assert.equal(second.req.op,'finishGroupRole')
  assert.equal(second.req.speakerId,plan.speakers[1]);assert.notEqual(second.req.fingerprint,r1.req.fingerprint)
  assert.ok(second.req.messages.some(m=>m.role==='user'&&m.content.includes('第一角色独立回复')))
  assert.equal((await runAsset({...groupRole,groupPrefix:[{...prefix[0],speakerId:plan.speakers[1]}]})).req.op,'fail')
  assert.equal((await runAsset(groupRole)).req.op,'fail')
  assert.equal((await runAsset({...roleCommit,groupPrefix:prefix,replySeed:'role-2'})).req.op,'fail')
  const secondSave=await runAsset({...roleCommit,groupPrefix:prefix,expectedFingerprint:second.req.fingerprint,replySeed:'role-2',responseContent:'第二角色独立回复'})
  assert.equal(secondSave.req.op,'finishGroupRoleCommit');assert.equal(secondSave.req.speakerId,plan.speakers[1])
  db.exec('ROLLBACK')
  assert.deepEqual(db.prepare('SELECT * FROM messages ORDER BY id').all(),before)
  // The real canonical repository inserts one reply per selected actor,
  // re-reading live context after the first reply. All are in the outer
  // native-style transaction; a failed second phase leaves no partial reply.
  const commitScope={...nativeScope,mode:'group-commit-fixture',expectedFingerprint:plan.fingerprint,replySeed:'group-batch-test',replyCreatedAt:900001}
  db.exec('BEGIN IMMEDIATE')
  try{const bad=await runAsset(commitScope,Infinity,true);assert.equal(bad.req.op,'fail')}
  finally{db.exec('ROLLBACK')}
  assert.deepEqual(db.prepare('SELECT * FROM messages ORDER BY id').all(),before)
  db.exec('BEGIN IMMEDIATE')
  const batch=await runAsset(commitScope)
  if(batch.req.op!=='finishGroupBatch'){db.exec('ROLLBACK');assert.fail(JSON.stringify(batch.req))}
  db.exec('COMMIT')
  const replies=batch.req.batch.replies
  assert.deepEqual(replies.map(r=>r.speakerId),plan.speakers)
  assert.notEqual(replies[0].contextFingerprint,replies[1].contextFingerprint)
  const saved=db.prepare('SELECT id,sender_id,reply_to_message_id,reply_to_revision,turn_id,content FROM messages WHERE reply_to_message_id=? ORDER BY created_at,id').all(source.id)
  assert.equal(saved.length,2)
  assert.deepEqual(saved.map(r=>r.sender_id),plan.speakers)
  assert.deepEqual(saved.map(r=>r.id),replies.map(r=>r.messageId))
  assert.ok(saved.every(r=>r.reply_to_revision===1&&r.turn_id===source.turnId))
  db.exec('BEGIN IMMEDIATE')
  const replay=await runAsset(commitScope);assert.equal(replay.req.op,'fail');db.exec('ROLLBACK')
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE reply_to_message_id=?').get(source.id).n,2)
  assert.equal(db.prepare('PRAGMA foreign_key_check').all().length,0)
  // The native policy helper uses these exact existing business catalog
  // statements, not a separately invented update or schema migration.
  const java=await readFile(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeGroupLimits.java',import.meta.url),'utf8')
  const extract=name=>[...new RegExp('static final String '+name+'=([\\s\\S]+?);').exec(java)[1].matchAll(/"(?:[^"\\]|\\.)*"/g)].map(x=>JSON.parse(x[0])).join('')
  const overviewSql=extract('OVERVIEW'),updateSql=extract('UPDATE')
  assert.equal(overviewSql,chatViewQueries[0]);assert.equal(updateSql,conversationWrites.update)
  for(const [sql,mode,arity] of [[overviewSql,'query',2],[updateSql,'write',10]]){
    assert.ok(Object.values(catalog.statements).some(x=>x.sql===sql&&x.mode===mode&&x.arity===arity&&x.phase==='business'))
  }
  const overview=db.prepare(overviewSql).get(world.id,group.id)
  const args=[overview.title,overview.mode,overview.last_read_at,1,1,overview.reply_timing_enabled,overview.reply_wait_ms,world.id,group.id,overview.revision]
  const beforePolicy=db.prepare('SELECT * FROM conversations WHERE world_id=? AND id=?').get(world.id,group.id)
  // Cross-world and stale CAS both refuse. Then actual exact update and
  // independent detached group plan use the new limits, not old defaults.
  assert.equal(Number(db.prepare(updateSql).run(...args.slice(0,7),'wrong-world',group.id,overview.revision).changes),0)
  assert.equal(Number(db.prepare(updateSql).run(...args.slice(0,9),overview.revision+1).changes),0)
  assert.equal(Number(db.prepare(updateSql).run(...args).changes),1)
  const afterPolicy=db.prepare('SELECT * FROM conversations WHERE world_id=? AND id=?').get(world.id,group.id)
  assert.deepEqual({...afterPolicy},{...beforePolicy,max_speakers:1,max_messages:1,revision:overview.revision+1})
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE reply_to_message_id=?').get(source.id).n,2)
  readOnly=false
  const secondSource={...source,id:'group-native-limit-source',turnId:'group-native-limit-turn',batchId:'group-native-limit-turn',createdAt:900101}
  await messages.insert(secondSource)
  readOnly=true
  const changedInput={scope,source:{id:secondSource.id,revision:1},conversationRevision:afterPolicy.revision,messages,domains,assertOwner:()=>{}}
  const changedPlan=await readKanataSqliteGroupReplyPlan(changedInput)
  assert.equal(changedPlan.maxSpeakers,1);assert.equal(changedPlan.maxMessages,1);assert.equal(changedPlan.speakers.length,1)
  const changedScope={...nativeScope,sourceId:secondSource.id,conversationRevision:afterPolicy.revision}
  const limited=await runAsset(changedScope)
  assert.equal(limited.req.op,'finishGroupPlan');assert.equal(limited.req.plan.maxSpeakers,1);assert.equal(limited.req.plan.maxMessages,1)
  assert.equal(limited.req.plan.speakers.length,1)
  assert.equal((await runAsset({...changedScope,conversationRevision:overview.revision})).req.op,'fail')
})

test('group deferred task remains running after first durable role and atomically completes with the final exact role',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  const operation={async transaction(work){db.exec('BEGIN IMMEDIATE');try{
    const result=await work({async query(sql,args=[]){return db.prepare(sql).all(...args)},
      async execute(sql,args=[]){return {affectedRows:Number(db.prepare(sql).run(...args).changes)}}})
    db.exec('COMMIT');return result
  }catch(error){db.exec('ROLLBACK');throw error}}}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=m2Fixture();await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
  const group=fixture.conversations.find(c=>c.type==='group'),scope={worldId:group.worldId,conversationId:group.id}
  const identity=fixture.identities.find(i=>i.worldId===scope.worldId)
  const actors=fixture.instances.filter(i=>i.worldId===scope.worldId&&group.participantIds.includes(i.id)).slice(0,2)
  const source={...scope,id:'group-deferred-proof',role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content:actors.map(actor=>'@'+resolveKanataCharacter(fixture,actor.id).name).join(' ')+' 群聊等待',createdAt:900000,
    revision:1,status:'complete',turnId:'group-deferred-proof-turn',batchId:'group-deferred-proof-turn'}
  let seq=0
  const tools={id:()=>`deferred-group-proof-${++seq}`,clock:()=>910001}
  const messages=createKanataMessageRepository(operation,tools),domains=createKanataSqliteDomains(operation,tools),deferred=createKanataDeferredReplyRepository(operation)
  await messages.insert(source)
  const task={id:'group-deferred-task',sourceId:source.id,sourceRevision:1,notBefore:910000,expiresAt:1200000,activityDelay:false}
  await deferred.schedule(scope,task,false);assert.equal((await deferred.claim(scope,910000)).id,task.id)
  const plan=await readKanataSqliteGroupReplyPlan({scope,source,conversationRevision:group.revision,messages,domains,assertOwner(){}})
  assert.equal(plan.speakers.length,2)
  const state=()=>({...db.prepare('SELECT state,attempt,lease_until FROM background_tasks WHERE world_id=? AND conversation_id=? AND id=?').get(scope.worldId,scope.conversationId,task.id)})
  const replies=()=>db.prepare("SELECT id,sender_id,reply_to_message_id,reply_to_revision,turn_id,content FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=? AND role='assistant' ORDER BY created_at,id")
    .all(scope.worldId,scope.conversationId,source.id).map(row=>({...row}))
  const running={state:'running',attempt:1,lease_until:1030000}
  assert.deepEqual(state(),running);assert.equal(replies().length,0)
  async function role(prefix,wrongTerminal=false){
    return operation.transaction(async tx=>{
      const pinned={transaction:async fn=>fn(tx)},pinnedMessages=createKanataMessageRepository(pinned,tools),pinnedDomains=createKanataSqliteDomains(pinned,tools)
      const readRole=()=>readKanataSqliteGroupRoleContext({scope,source,conversationRevision:group.revision,
        plan,prefix,messages:pinnedMessages,domains:pinnedDomains,assertOwner(){}})
      const current=await readRole(),instanceId=current.instanceId
      assert.equal(instanceId,plan.speakers[prefix.length]);assert.deepEqual(state(),running)
      const saved=await commitKanataSqlitePreparedReply({scope,source,conversationRevision:group.revision,instanceId,
        expectedFingerprint:current.context.fingerprint,readCurrent:async()=>(await readRole()).context,messages:pinnedMessages,
        responseContent:'延迟角色 '+(prefix.length+1),bubbleLimit:1,...tools,assertOwner(){}})
      if(prefix.length+1===plan.speakers.length){
        const result=await tx.execute(deferredReplyWrites.finish,['succeeded','',scope.worldId,scope.conversationId,wrongTerminal?'invalid-task':task.id])
        if(result.affectedRows!==1)throw Error('GROUP_DEFERRED_FINISH_REFUSED')
      }
      return {speakerId:instanceId,messageId:saved.messageIds[0]}
    })
  }
  const first=await role([])
  const one=replies();assert.equal(one.length,1);assert.equal(one[0].id,first.messageId);assert.deepEqual(state(),running)
  await assert.rejects(role([first],true),/GROUP_DEFERRED_FINISH_REFUSED/)
  assert.deepEqual(replies(),one);assert.deepEqual(state(),running)
  const second=await role([first]);assert.equal(second.speakerId,plan.speakers[1])
  assert.equal(replies().length,2);assert.deepEqual(replies().map(r=>r.id),[first.messageId,second.messageId])
  for(const row of replies()){assert.equal(row.reply_to_message_id,source.id);assert.equal(row.reply_to_revision,1);assert.equal(row.turn_id,source.turnId)}
  assert.deepEqual(state(),{state:'succeeded',attempt:1,lease_until:0});assert.equal(await deferred.claim(scope,910001),null)
})

test('group activity planning observes fresh source in one pinned SQLite transaction and rolls it back with task on fault',async t=>{
  const {busyActor,activityTimingWorld}=await import('../src/features/chat/storage/sqlite/kanataAutonomyRepository.js')
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  const operation={async transaction(work){db.exec('BEGIN IMMEDIATE');try{
    const result=await work({async query(sql,args=[]){return db.prepare(sql).all(...args)},
      async execute(sql,args=[]){return {affectedRows:Number(db.prepare(sql).run(...args).changes)}}})
    db.exec('COMMIT');return result
  }catch(error){db.exec('ROLLBACK');throw error}}}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=m2Fixture();await operation.transaction(async tx=>{for(const {sql,parameters} of m2FixtureCommands(fixture))await tx.execute(sql,parameters)})
  const group=fixture.conversations.find(c=>c.type==='group'),scope={worldId:group.worldId,conversationId:group.id}
  const identity=fixture.identities.find(i=>i.worldId===scope.worldId)
  const actors=fixture.instances.filter(i=>i.worldId===scope.worldId&&group.participantIds.includes(i.id)).slice(0,2)
  const source={...scope,id:'timing-group-new-source',role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content:actors.map(actor=>'@'+resolveKanataCharacter(fixture,actor.id).name).join(' ')+' 活动等待',createdAt:900000,
    revision:1,status:'complete',turnId:'timing-group-turn',batchId:'timing-group-turn'}
  db.prepare('UPDATE worlds SET autonomy_enabled=1 WHERE id=?').run(scope.worldId)
  db.prepare('UPDATE character_instances SET autonomy_enabled=1,energy=0.1 WHERE world_id=? AND id=?').run(scope.worldId,actors[0].id)
  const tools={id:()=>{throw Error('unexpected new source id')},clock:()=>910001}
  const task={id:'group-timing-task',sourceId:source.id,sourceRevision:1,notBefore:920000,expiresAt:1200000,activityDelay:true}
  async function configured(fault){
    return operation.transaction(async tx=>{
      const pinned={transaction:async fn=>fn(tx)}
      const messages=createKanataMessageRepository(pinned,tools),domains=createKanataSqliteDomains(pinned,tools)
      await messages.insert(source)
      const plan=await readKanataSqliteGroupReplyPlan({scope,source,conversationRevision:group.revision,messages,domains,assertOwner(){}})
      assert.deepEqual(new Set(plan.speakers),new Set(actors.map(a=>a.id)))
      assert.equal((await tx.query(activityTimingWorld,[scope.worldId]))[0].autonomy_enabled,1)
      const flags=await Promise.all(plan.speakers.map(id=>tx.query(busyActor,[scope.worldId,id,1,100,100])))
      assert.ok(flags.some(flag=>flag[0]?.busy===1))
      await createKanataDeferredReplyRepository(pinned).schedule(scope,task,false)
      if(fault)throw Error('group timing fault after task insert')
      return plan
    })
  }
  const sourceCount=()=>db.prepare('SELECT count(*) AS n FROM messages WHERE id=?').get(source.id).n
  const taskCount=()=>db.prepare('SELECT count(*) AS n FROM background_tasks WHERE id=?').get(task.id).n
  await assert.rejects(configured(true),/group timing fault/)
  assert.equal(sourceCount(),0);assert.equal(taskCount(),0)
  await configured(false);assert.equal(sourceCount(),1);assert.equal(taskCount(),1)
  const row=db.prepare("SELECT deferred_message_id,state,json_extract(metadata_json,'$.deferredReply.activityDelay') AS activity FROM background_tasks WHERE id=?").get(task.id)
  assert.equal(row.deferred_message_id,source.id);assert.equal(row.state,'pending');assert.equal(row.activity,1)
})
