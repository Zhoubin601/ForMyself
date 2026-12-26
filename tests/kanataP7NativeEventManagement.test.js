import test from 'node:test'
import assert from 'node:assert/strict'
import {eventPlanDdl,eventPlanWrites} from '../src/features/chat/storage/sqlite/kanataEventPlanOrder.js'
import {createKanataMessageRepository} from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import {eventCompatFixture} from './helpers/kanataEventCompatFixture.js'
import {eventManagementAuditProof,eventManagementOutcomeAuditProof,eventManagementOutcomeReplacementProof,runKanataP7NativeEventManagement} from '../src/application/kanataP7NativeEventManagement.js'
test('native owner event management: preview no durable writes, stale/foreign refusal, correction candidate and explicit uncertainty',async t=>{
  const h=await eventCompatFixture();t.after(h.close)
  let seq=0,live=true,failAfter=false
  const statements=new Map()
  const operation={transaction:fn=>h.operation.transaction(async raw=>{
    const result=await fn({query:async(sql,args)=>{statements.set(sql,'query');return raw.query(sql,args)},
      execute:async(sql,args)=>{statements.set(sql,/^CREATE/i.test(sql)?'ddl':'write');return raw.execute(sql,args)}})
    if(failAfter)throw Error('commit refused')
    return result
  })}
  const run=request=>runKanataP7NativeEventManagement({request,operation,assertOwner:()=>{if(!live)throw Error('OWNER_REVOKED')},
    now:2000000,id:()=>`native-event-${++seq}`,commandId:'native-event-correction'})
  const root=await h.domains.events.proposeAcknowledged(h.fields,'native-root');await h.domains.events.commitAcknowledged(h.worldId,root.id,1)
  const child=await h.domains.events.proposeAcknowledged({...h.fields,causedByEventIds:[root.id]},'native-child');await h.domains.events.commitAcknowledged(h.worldId,child.id,1)
  const uncertain=await h.domains.events.proposeAcknowledged({...h.fields,causality:'unknown'},'native-uncertain');await h.domains.events.commitAcknowledged(h.worldId,uncertain.id,1)
  const scope={worldId:h.worldId,eventId:root.id}
  const snapshot=()=>JSON.stringify(['world_events','world_effects','effect_baselines','event_audits','memories','relationships'].map(table=>h.db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const before=snapshot()
  let preview=await run({stage:'preview',...scope})
  assert.equal(snapshot(),before);assert.equal(preview.plan.revokeCount,2);assert.ok(preview.plan.uncertainCount>0)
  for(const [sql,mode] of statements)if(mode!=='query')assert.ok([...eventPlanDdl,...eventPlanWrites].includes(sql),sql.slice(0,180))
  const commit={stage:'confirm',...scope,plan:preview.plan,decision:'keep-independent',summary:'合成修正说明'}
  await assert.rejects(run({...commit,worldId:h.fixture.worlds.find(w=>w.id!==h.worldId).id}),/REFUSED/)
  const {decision:_decision,...missing}=commit
  await assert.rejects(run(missing),/REFUSED/)
  live=false;await assert.rejects(run(commit),/OWNER_REVOKED/);live=true
  assert.equal(snapshot(),before)
  await h.domains.events.proposeAcknowledged({...h.fields,summary:'new independent event'},'native-independent')
  const changed=snapshot()
  await assert.rejects(run(commit),/PREVIEW_STALE/);assert.equal(snapshot(),changed)
  preview=await run({stage:'preview',...scope})
  const fresh={...commit,plan:preview.plan}
  failAfter=true;await assert.rejects(run(fresh),/commit refused/);failAfter=false;assert.equal(snapshot(),changed)
  const receipt=await run(fresh)
  assert.equal(receipt.revoked,2);assert.equal(receipt.needsReview,0)
  assert.equal((await h.domains.events.managedEvent(h.worldId,root.id)).status,'revoked')
  assert.equal((await h.domains.events.managedEvent(h.worldId,child.id)).status,'revoked')
  assert.equal((await h.domains.events.managedEvent(h.worldId,uncertain.id)).status,'committed')
  const replacement=await h.domains.events.managedEvent(h.worldId,receipt.id)
  assert.equal(replacement.status,'candidate');assert.equal(replacement.summary,'合成修正说明')
  assert.equal(h.db.prepare('SELECT replaces_event_id FROM world_events WHERE world_id=? AND id=?').get(h.worldId,receipt.id).replaces_event_id,root.id)
})

import {EVENT_MANAGEMENT_STATEMENTS,EVENT_MANAGEMENT_PREVIEW_STATEMENTS} from '../scripts/kanata-native-event-management-statements.mjs'
import {mkdtempSync,rmSync,readFileSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {execFileSync} from 'node:child_process'
import {runInNewContext} from 'node:vm'
const bundledModes=new Map(),previewModes=new Map()
test('detached actual compiled event management asset uses the signed business catalog for correction and revoke',async t=>{
  const dir=mkdtempSync(join(tmpdir(),'p7-event-management-'));t.after(()=>rmSync(dir,{recursive:true,force:true}))
  execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
  const source=readFileSync(join(dir,'kanata-sqlite-native-event-management.js'),'utf8')
  const allowed=JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-event-management-statements.json'),'utf8'))
  const allowedPreview=JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-event-management-preview-statements.json'),'utf8'))
  assert.deepEqual(allowed,EVENT_MANAGEMENT_STATEMENTS);assert.deepEqual(allowedPreview,EVENT_MANAGEMENT_PREVIEW_STATEMENTS)
  execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
  const catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
  let seq=0
  for(const scenario of ['support-correct','support-revoke','move-correct','rest-revoke','source-correct','life-correct']){
    const correct=scenario.endsWith('correct'),kind=['source-correct','life-correct'].includes(scenario)?'move':scenario.split('-')[0]
    const h=await eventCompatFixture();t.after(h.close)
    const rel=h.db.prepare('SELECT id,from_id,to_id FROM relationships WHERE world_id=? AND from_id=? LIMIT 1').get(h.worldId,h.instanceId)
    let fields=kind==='support'?{...h.fields,kind,action:{relationshipId:rel.id},participantIds:[rel.from_id,rel.to_id]}
      :{...h.fields,kind,action:kind==='move'?{instanceId:h.instanceId,location:'本次合成地点'}:{instanceId:h.instanceId}}
    if(['source-correct','life-correct'].includes(scenario)){
      const messages=createKanataMessageRepository(h.operation,{id:()=> 'asset-message',clock:()=>1800000})
      let lifeSources=[]
      if(scenario==='life-correct'){
        const prior=h.db.prepare("SELECT revision FROM life_grants WHERE world_id=? AND instance_id=? AND module_id='todo'").get(h.worldId,h.instanceId)
        const grant=await h.domains.autonomy.setGrant(h.worldId,h.instanceId,'todo',prior?.revision??null,{read:true,remember:true,share:false})
        lifeSources=[{grantId:grant.id,revision:grant.revision,moduleId:'todo',instanceId:h.instanceId,fingerprint:'b'.repeat(64)}]
      }
      await messages.insert({...h.fixture.messages[0],id:'asset-source',revision:1,lifeSources})
      fields={...fields,sourceRefs:[{messageId:'asset-source',revision:1}]}
    }
    const root=await h.domains.events.proposeAcknowledged(fields,'asset-root');await h.domains.events.commitAcknowledged(h.worldId,root.id,1)
    const child=await h.domains.events.proposeAcknowledged({...fields,causedByEventIds:[root.id]},'asset-child');await h.domains.events.commitAcknowledged(h.worldId,child.id,1)
    const uncertain=await h.domains.events.proposeAcknowledged({...fields,causality:'unknown'},'asset-uncertain');await h.domains.events.commitAcknowledged(h.worldId,uncertain.id,1)
    let expected=2
    if(scenario==='move-correct'){
      // Real bounded preview pagination and chunked world-signature source.
      for(let n=0;n<31;n++){
        const extra=await h.domains.events.proposeAcknowledged({...h.fields,kind:'note',causedByEventIds:[root.id]},'asset-child-'+n)
        await h.domains.events.commitAcknowledged(h.worldId,extra.id,1);expected++
      }
      h.db.prepare("UPDATE world_events SET extensions_json=json_set(extensions_json,'$.syntheticLarge',?) WHERE id=?")
        .run('界😀'.repeat(3000),child.id)
    }
    h.db.prepare("INSERT INTO memories(id,world_id,owner_type,owner_id,owner_instance_id,layer,memory_key,content,status,revision,visibility) VALUES('asset-memory',?,'character',?,?,'L3','synthetic','synthetic','active',1,'private')").run(h.worldId,h.instanceId,h.instanceId)
    h.db.prepare("INSERT INTO memory_events(world_id,memory_id,event_id) VALUES(?,'asset-memory',?)").run(h.worldId,root.id)
    const scope={worldId:h.worldId,eventId:root.id};let revoked=false
    const commitTicket='ca8724c2-9f0a-4daa-9ac9-999999999999'
    async function execute(request){
      return h.operation.transaction(async()=>{
        const result=await new Promise((resolve,reject)=>{
          const timeout=setTimeout(()=>reject(Error('asset timeout')),10000)
          const value=x=>JSON.stringify({ok:true,value:x})
          const bridge={invoke(raw){
            const req=JSON.parse(raw)
            try{
              if(req.op==='scope')return value({request,now:2000000,key:request.stage==='confirm'?commitTicket:'ca8724c2-9f0a-4daa-9ac9-'+String(++seq).padStart(12,'0')})
              if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return value(null)}
              if(revoked)return '{"ok":false}'
              if(req.op==='current')return value(null)
              const entry=catalog[req.id]
              assert.equal(entry?.phase,'business');assert.equal(entry.arity,req.args.length)
              assert.equal((request.stage==='preview'?allowedPreview:allowed)[req.id],entry.mode)
              bundledModes.set(req.id,entry.mode)
              if(request.stage==='preview')previewModes.set(req.id,entry.mode)
              if(req.op==='query'){assert.equal(entry.mode,'query');return value(h.db.prepare(entry.sql).all(...req.args))}
              assert.equal(req.op,'execute');assert.ok(['ddl','write'].includes(entry.mode))
              if(entry.mode==='ddl'){h.db.exec(entry.sql);return value({affectedRows:0})}
              return value({affectedRows:Number(h.db.prepare(entry.sql).run(...req.args).changes)})
            }catch(error){clearTimeout(timeout);reject(error);return '{"ok":false}'}
          }}
          runInNewContext(source,{window:{P7EventManagement:bridge},TextEncoder,TextDecoder})
        })
        if(result.op!=='finish')throw Error('P7_EVENT_MANAGEMENT_REFUSED')
        return result.receipt
      })
    }
    const preview=await execute({stage:'preview',...scope})
    assert.equal(preview.plan.revokeCount,expected);assert.equal(preview.plan.impact.revokeMemories,1)
    let page=preview,seen=page.entries.length
    while(page.cursor){page=await execute({stage:'preview',...scope,cursor:page.cursor});assert.deepEqual(page.plan,preview.plan);seen+=page.entries.length}
    assert.equal(seen,preview.plan.revokeCount+preview.plan.uncertainCount)
    const request={stage:'confirm',...scope,plan:preview.plan,decision:correct?'keep-independent':'mark-needs-review',
      ...(correct&&{summary:'合成修正'})}
    revoked=true;await assert.rejects(execute(request),/REFUSED/);revoked=false
    const receipt=await execute(request);assert.equal(receipt.revoked,expected)
    const key=JSON.stringify([correct?'event:correct-confirmed':'event:revoke-confirmed',h.worldId,root.id,'event-management-'+commitTicket])
    assert.equal(h.db.prepare('SELECT result_id FROM domain_command_receipts WHERE command_key=?').get(key).result_id,correct?receipt.id:root.id)
    assert.equal(h.db.prepare(eventManagementAuditProof).get(h.worldId,root.id,2,3,preview.plan.signature).n,1)
    assert.equal(h.db.prepare(eventManagementOutcomeAuditProof).get(h.worldId,root.id,2,3).n,1)
    if(correct)assert.equal(h.db.prepare(eventManagementOutcomeReplacementProof).get(h.worldId,receipt.id).replaces_event_id,root.id)
    assert.equal((await h.domains.events.managedEvent(h.worldId,root.id)).status,'revoked')
    assert.equal((await h.domains.events.managedEvent(h.worldId,uncertain.id)).status,correct?'committed':'needsReview')
    assert.equal(h.db.prepare("SELECT status FROM memories WHERE id='asset-memory'").get().status,'stale')
    if(correct)assert.equal((await h.domains.events.managedEvent(h.worldId,receipt.id)).status,'candidate')
  }
  assert.deepEqual(Object.fromEntries([...previewModes].sort()),allowedPreview)
  assert.deepEqual(Object.fromEntries([...bundledModes].sort()),allowed)
})

test('native event-management Java exact statement maps match both compiled asset allowlists',()=>{
  const java=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeEventManagement.java','utf8')
  for(const [name,expected] of [['MODES',EVENT_MANAGEMENT_STATEMENTS],['PREVIEW_MODES',EVENT_MANAGEMENT_PREVIEW_STATEMENTS]]){
    const start=java.indexOf(' '+name+'=Map.ofEntries('),end=java.indexOf(');',start)
    assert.ok(start>=0&&end>start)
    const entries=Object.fromEntries([...java.slice(start,end).matchAll(/Map.entry\("([0-9a-f]{64})","(query|write|ddl)"\)/g)].map(row=>[row[1],row[2]]))
    assert.deepEqual(entries,expected)
  }
})
