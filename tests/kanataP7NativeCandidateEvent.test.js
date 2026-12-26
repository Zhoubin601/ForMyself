import test from 'node:test'
import assert from 'node:assert/strict'
import {eventCompatFixture} from './helpers/kanataEventCompatFixture.js'
import {candidateEventPreviewSql,candidateEventActorSql,candidateEventRelationshipSql,candidateEventRelationOriginSql,candidateEventAuditSql,candidateEventEffectCountSql,candidateEventCommittedEffectsSql,runKanataP7NativeCandidateEvent} from '../src/application/kanataP7NativeCandidateEvent.js'

for(const kind of ['move','rest','support','conflict','note','promise'])test('candidate '+kind+': exact rule preview, stale target and summary refuse, real commit and receipt',async t=>{
  const h=await eventCompatFixture();t.after(h.close)
  let seq=0,live=true,failCommit=false
  const operation={transaction:fn=>h.operation.transaction(async tx=>{
    const result=await fn(tx)
    if(failCommit)throw Error('commit refused')
    return result
  })}
  const run=request=>runKanataP7NativeCandidateEvent({request,operation,assertOwner:()=>{if(!live)throw Error('OWNER_REVOKED')},
    now:2000000,id:()=>`candidate-signed-${++seq}`})
  const rel=h.db.prepare('SELECT id,from_id,to_id FROM relationships WHERE world_id=? AND from_id=? LIMIT 1').get(h.worldId,h.instanceId)
  const useRel=['support','conflict'].includes(kind)
  const fields={...h.fields,kind,participantIds:useRel?[rel.from_id,rel.to_id]:[h.instanceId],
    ...(kind==='move'?{action:{instanceId:h.instanceId,location:'精确新位置'}}:kind==='rest'?{action:{instanceId:h.instanceId}}:useRel?{action:{relationshipId:rel.id}}:{})}
  const {id}=await h.domains.events.proposeAcknowledged(fields,'candidate-preview-'+kind)
  const scope={worldId:h.worldId,eventId:id,revision:1}
  const snapshot=()=>JSON.stringify(['world_events','world_effects','effect_baselines','event_audits','relationships','character_instances','domain_command_receipts'].map(table=>h.db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const before=snapshot()
  let preview=await run({stage:'preview',...scope})
  assert.equal(snapshot(),before)
  assert.equal(preview.projection.effects.length,kind==='move'?1:kind==='rest'?2:useRel?3:0)
  if(kind==='move')assert.deepEqual(preview.projection.effects[0],{targetType:'instance',targetId:h.instanceId,path:'state.location',operation:'set',value:'精确新位置',ruleVersion:1,
    current:h.db.prepare('SELECT location FROM character_instances WHERE world_id=? AND id=?').get(h.worldId,h.instanceId).location,
    targetRevision:h.db.prepare('SELECT revision FROM character_instances WHERE world_id=? AND id=?').get(h.worldId,h.instanceId).revision})
  const command={stage:'confirm',...scope,expected:preview.projection}
  await assert.rejects(run({...command,worldId:h.fixture.worlds.find(w=>w.id!==h.worldId).id}),/REFUSED/)
  live=false;await assert.rejects(run(command),/OWNER_REVOKED/);live=true
  assert.equal(snapshot(),before)
  if(kind==='move'){
    h.db.prepare("UPDATE character_instances SET location='另一个当前地点' WHERE world_id=? AND id=?").run(h.worldId,h.instanceId)
    const changed=snapshot()
    await assert.rejects(run(command),/REFUSED/);assert.equal(snapshot(),changed)
    preview=await run({stage:'preview',...scope})
  }
  if(preview.projection.effects.length){
    const target=preview.projection.effects[0]
    const table=target.targetType==='relationship'?'relationships':'character_instances'
    h.db.prepare('UPDATE '+table+' SET revision=revision+1 WHERE world_id=? AND id=?').run(h.worldId,target.targetId)
    const changed=snapshot()
    await assert.rejects(run({...command,expected:preview.projection}),/REFUSED/);assert.equal(snapshot(),changed)
    preview=await run({stage:'preview',...scope})
  }
  h.db.prepare("UPDATE world_events SET summary=summary||'新' WHERE world_id=? AND id=?").run(h.worldId,id)
  await assert.rejects(run({...command,expected:preview.projection}),/REFUSED/)
  preview=await run({stage:'preview',...scope})
  const fresh={...command,expected:preview.projection},changed=snapshot()
  failCommit=true;await assert.rejects(run(fresh),/commit refused/);failCommit=false
  assert.equal(snapshot(),changed)
  const missing=await run({stage:'outcome',...scope});assert.equal(missing.status,'notRecorded')
  const receipt=await run(fresh)
  assert.equal(receipt.stage,'confirm');assert.equal(receipt.revision,2);assert.equal(receipt.effectCount,preview.projection.effects.length)
  assert.equal((await h.domains.events.managedEvent(h.worldId,id)).status,'committed')
  const after=snapshot()
  await assert.rejects(run(fresh),/REFUSED/)
  assert.deepEqual(await run({stage:'outcome',...scope}),{stage:'outcome',worldId:h.worldId,eventId:id,revision:1,status:'confirmed',currentRevision:2,currentStatus:'committed'})
  assert.equal(snapshot(),after)
})

import {CANDIDATE_EVENT_PREVIEW_STATEMENTS,CANDIDATE_EVENT_CONFIRM_STATEMENTS,CANDIDATE_EVENT_OUTCOME_STATEMENTS} from '../scripts/kanata-native-candidate-event-statements.mjs'
import {execFileSync} from 'node:child_process'
import {mkdtempSync,rmSync,readFileSync} from 'node:fs'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {runInNewContext} from 'node:vm'
import {createKanataMessageRepository} from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
test('detached candidate confirmation uses exact shared rule and actual business catalog; separate preview/confirm/outcome',async t=>{
  const dir=mkdtempSync(join(tmpdir(),'p7-candidate-event-'));t.after(()=>rmSync(dir,{recursive:true,force:true}))
  execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
  const catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8')).statements
  execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
  const code=readFileSync(join(dir,'kanata-sqlite-native-candidate-event.js'),'utf8')
  const allowed=JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-candidate-event-statements.json'),'utf8'))
  assert.deepEqual(allowed,{preview:CANDIDATE_EVENT_PREVIEW_STATEMENTS,confirm:CANDIDATE_EVENT_CONFIRM_STATEMENTS,outcome:CANDIDATE_EVENT_OUTCOME_STATEMENTS})
  const modes={preview:new Map(),confirm:new Map(),outcome:new Map()}
  let seq=0
  for(const scenario of ['move','rest','support','conflict','note','promise','source','life','corrected-move']){
    const h=await eventCompatFixture();t.after(h.close)
    const kind=['source','life','corrected-move'].includes(scenario)?'move':scenario
    const rel=h.db.prepare('SELECT id,from_id,to_id FROM relationships WHERE world_id=? AND from_id=? LIMIT 1').get(h.worldId,h.instanceId)
    const useRel=['support','conflict'].includes(kind)
    let fields={...h.fields,kind,participantIds:useRel?[rel.from_id,rel.to_id]:[h.instanceId],
      ...(kind==='move'?{action:{instanceId:h.instanceId,location:'合成候选地点'}}:kind==='rest'?{action:{instanceId:h.instanceId}}:useRel?{action:{relationshipId:rel.id}}:{})}
    if(['source','life'].includes(scenario)){
      const messages=createKanataMessageRepository(h.operation,{id:()=> 'candidate-source',clock:()=>1800000})
      let lifeSources=[]
      if(scenario==='life'){
        const prior=h.db.prepare("SELECT revision FROM life_grants WHERE world_id=? AND instance_id=? AND module_id='todo'").get(h.worldId,h.instanceId)
        const grant=await h.domains.autonomy.setGrant(h.worldId,h.instanceId,'todo',prior?.revision??null,{read:true,remember:true,share:false})
        lifeSources=[{grantId:grant.id,revision:grant.revision,moduleId:'todo',instanceId:h.instanceId,fingerprint:'b'.repeat(64)}]
      }
      await messages.insert({...h.fixture.messages[0],id:'candidate-source',revision:1,lifeSources})
      fields={...fields,sourceRefs:[{messageId:'candidate-source',revision:1}]}
    }
    let {id}=await h.domains.events.proposeAcknowledged(fields,'candidate-asset-'+scenario)
    let original=null
    if(scenario==='corrected-move'){
      original=id;await h.domains.events.commitAcknowledged(h.worldId,original,1)
      const prior=(await h.domains.events.openRevocation(h.worldId,original)).plan
      const replacement=await h.domains.events.correctConfirmed(prior,'keep-independent','candidate-corrected-move','合成历史修正')
      id=replacement.id
      assert.equal((await h.domains.events.managedEvent(h.worldId,original)).status,'revoked')
      assert.equal(h.db.prepare('SELECT replaces_event_id FROM world_events WHERE world_id=? AND id=?').get(h.worldId,id).replaces_event_id,original)
    }
    const scope={worldId:h.worldId,eventId:id,revision:1}
    const execute=request=>h.operation.transaction(async()=>{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('candidate asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok({request,now:2000000,key:'b23e0f89-5238-4fee-a242-'+String(++seq).padStart(12,'0')})
            if(req.op==='finish'||req.op==='fail'){clearTimeout(timeout);resolve(req);return ok(null)}
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id]
            assert.equal(entry?.phase,'business');assert.equal(entry.arity,req.args.length);assert.equal(allowed[request.stage][req.id],entry.mode)
            modes[request.stage].set(req.id,entry.mode)
            if(req.op==='query'){assert.equal(entry.mode,'query');return ok(h.db.prepare(entry.sql).all(...req.args))}
            assert.equal(request.stage,'confirm');assert.equal(req.op,'execute')
            if(entry.mode==='ddl'){h.db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(entry.mode,'write');return ok({affectedRows:Number(h.db.prepare(entry.sql).run(...req.args).changes)})
          }catch(error){clearTimeout(timeout);reject(error);return '{"ok":false}'}
        }}
        runInNewContext(code,{window:{P7CandidateEvent:bridge},TextEncoder,TextDecoder})
      })
      if(result.op!=='finish')throw Error('P7_CANDIDATE_EVENT_REFUSED')
      return result.receipt
    })
    const preview=await execute({stage:'preview',...scope})
    assert.equal(preview.projection.kind,kind)
    assert.equal((await execute({stage:'outcome',...scope})).status,'notRecorded')
    const result=await execute({stage:'confirm',...scope,expected:preview.projection})
    assert.equal(result.effectCount,preview.projection.effects.length);assert.equal(result.revision,2)
    assert.equal((await execute({stage:'outcome',...scope})).status,'confirmed')
    assert.equal((await h.domains.events.managedEvent(h.worldId,id)).status,'committed')
    if(original){
      assert.equal((await h.domains.events.managedEvent(h.worldId,original)).status,'revoked')
      assert.equal(h.db.prepare('SELECT replaces_event_id FROM world_events WHERE world_id=? AND id=?').get(h.worldId,id).replaces_event_id,original)
    }
  }
  assert.deepEqual(Object.fromEntries(Object.entries(modes).map(([k,v])=>[k,Object.fromEntries([...v].sort())])),allowed)
})

test('native candidate Java stage maps and independent SQL proofs equal shared source',()=>{
  const java=readFileSync('android/app/src/main/java/com/yubin/formyself/KanataP7NativeCandidateEvent.java','utf8')
  for(const [name,expected] of [['PREVIEW_MODES',CANDIDATE_EVENT_PREVIEW_STATEMENTS],['CONFIRM_MODES',CANDIDATE_EVENT_CONFIRM_STATEMENTS],['OUTCOME_MODES',CANDIDATE_EVENT_OUTCOME_STATEMENTS]]){
    const start=java.indexOf(' '+name+'=Map.ofEntries('),end=java.indexOf(');',start);assert.ok(start>=0&&end>start)
    const actual=Object.fromEntries([...java.slice(start,end).matchAll(/Map.entry\("([a-f0-9]{64})","(query|write|ddl)"\)/g)].map(m=>[m[1],m[2]]))
    assert.deepEqual(actual,expected)
  }
  const proofs=Object.fromEntries([...java.matchAll(/private static final String ([A-Z_]+)=("(?:[^"\\]|\\.)*");/g)].map(m=>[m[1],JSON.parse(m[2])]))
  assert.equal(proofs.PREVIEW,candidateEventPreviewSql)
  assert.equal(proofs.ACTOR,candidateEventActorSql)
  assert.equal(proofs.RELATIONSHIP,candidateEventRelationshipSql)
  assert.equal(proofs.ORIGIN,candidateEventRelationOriginSql)
  assert.equal(proofs.AUDIT,candidateEventAuditSql)
  assert.equal(proofs.EFFECT_COUNT,candidateEventEffectCountSql)
  assert.equal(proofs.EFFECTS,candidateEventCommittedEffectsSql)
})
