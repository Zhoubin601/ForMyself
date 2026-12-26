// @ts-check
// Native signed owner candidate confirmation: preview the existing domain rule
// operations and actual target revision, then commit only the exact reviewed
// candidate. This host candidate is not a native dispatch or production grant.
import {calculateEffects,createKanataEventRepository,ownerActivityIdentity} from '../features/chat/storage/sqlite/kanataEventRepository.js'
import {assertWritableWorld} from '../features/chat/storage/sqlite/kanataWorldRepository.js'
import {receiptQuery} from '../features/chat/storage/sqlite/kanataDomainRows.js'
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {validId,equalDto} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
export const candidateEventPreviewSql='SELECT status,revision,kind,visibility,effective_at,action_instance_id,action_relationship_id,action_location,substr(summary,1,2001) AS summary FROM world_events WHERE world_id=? AND id=?'
export const candidateEventActorSql='SELECT revision,mood,energy,location FROM character_instances WHERE world_id=? AND id=?'
export const candidateEventRelationshipSql='SELECT revision,trust,intimacy,understanding FROM relationships WHERE world_id=? AND id=?'
export const candidateEventAuditSql="SELECT count(*) AS n FROM event_audits WHERE world_id=? AND event_id=? AND previous_revision=? AND next_revision=? AND json_extract(previous_json,'$.status')='candidate' AND json_extract(next_json,'$.status')='committed'"
export const candidateEventRelationOriginSql='SELECT from_id FROM relationships WHERE world_id=? AND id=?'
export const candidateEventCommittedEffectsSql="SELECT target_type,target_id,path,operation,json_extract(value_json,'$') AS value,rule_version FROM world_effects WHERE world_id=? AND event_id=? ORDER BY target_type,target_id,path"
export const candidateEventEffectCountSql='SELECT count(*) AS n FROM world_effects WHERE world_id=? AND event_id=?'
const refused=()=>Error('P7_CANDIDATE_EVENT_REFUSED')
/** @param {unknown} ok */
function need(ok){if(!ok)throw refused()}
/** @param {unknown} n @returns {n is number} */
const safe=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=0
/** @param {Tx} tx @param {string} worldId @param {string} eventId @param {number} revision @param {number} now */
async function candidatePreview(tx,worldId,eventId,revision,now){
  const rows=await tx.query(candidateEventPreviewSql,[worldId,eventId]);need(rows.length===1)
  const r=rows[0]
  need(r.status==='candidate'&&r.revision===revision&&safe(revision)&&revision>=1&&revision<Number.MAX_SAFE_INTEGER
    &&typeof r.summary==='string'&&r.summary.length<=2000&&typeof r.effective_at==='number'&&safe(r.effective_at)
    &&typeof r.visibility==='string'&&['private','public','participants'].includes(r.visibility))
  const kind=r.kind===null?'note':r.kind
  need(typeof kind==='string'&&['note','promise','move','rest','support','conflict'].includes(kind))
  /** @type {NonNullable<import('../features/chat/domain/kanataTypes').WorldEvent['action']>} */
  const action={}
  if(r.action_instance_id!==null){need(validId(r.action_instance_id));action.instanceId=String(r.action_instance_id)}
  if(r.action_relationship_id!==null){need(validId(r.action_relationship_id));action.relationshipId=String(r.action_relationship_id)}
  if(r.action_location!==null){need(typeof r.action_location==='string'&&r.action_location.length<=200);action.location=String(r.action_location)}
  let seq=0
  const effects=await calculateEffects(tx,{id:eventId,worldId,kind:/** @type {import('../features/chat/domain/kanataTypes').WorldEvent['kind']} */(kind),action},
    {id:()=>`candidate-preview-${++seq}`,clock:()=>now})
  need(effects.length<=3)
  const projected=[]
  for(const effect of effects){
    const actor=effect.targetType==='instance'
    need(actor||effect.targetType==='relationship')
    const target=await tx.query(actor?candidateEventActorSql:candidateEventRelationshipSql,[worldId,effect.targetId]);need(target.length===1)
    const cell=target[0],field=effect.path.split('.')[1]
    need(typeof field==='string'&&Object.hasOwn(cell,field)&&safe(cell.revision)&&Number(cell.revision)>=1)
    const current=cell[field]
    need(typeof current==='number'&&Number.isFinite(current)||typeof current==='string'&&current.length<=2000)
    projected.push({targetType:effect.targetType,targetId:effect.targetId,path:effect.path,operation:effect.operation,value:effect.value,
      ruleVersion:effect.ruleVersion,targetRevision:cell.revision,current})
  }
  return {worldId,eventId,revision,summary:r.summary,visibility:r.visibility,effectiveAt:r.effective_at,kind,action,effects:projected}
}
/** @typedef {Awaited<ReturnType<typeof candidatePreview>>} Preview */
/** @typedef {{stage:'preview',worldId:string,eventId:string,revision:number}|{stage:'confirm',worldId:string,eventId:string,revision:number,expected:Preview}|{stage:'outcome',worldId:string,eventId:string,revision:number}} Request */
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number,id:()=>string}} input */
export async function runKanataP7NativeCandidateEvent({request,operation,assertOwner,now,id}){
  assertOwner()
  need(request&&validId(request.worldId)&&validId(request.eventId)&&safe(request.revision)&&request.revision>=1
    &&request.revision<Number.MAX_SAFE_INTEGER&&safe(now))
  const {worldId,eventId,revision}=request
  return operation.transaction(async raw=>{
    /** @type {Tx} */
    const tx={async query(sql,args){assertOwner();const v=await raw.query(sql,args);assertOwner();return v},
      async execute(sql,args){assertOwner();need(request.stage==='confirm');const v=await raw.execute(sql,args);assertOwner();return v}}
    const owner=await tx.query(ownerActivityIdentity,[worldId]);need(owner.length===1)
    if(request.stage==='outcome'){
      need(Object.keys(request).sort().join(',')==='eventId,revision,stage,worldId')
      const rows=await tx.query(candidateEventPreviewSql,[worldId,eventId]);need(rows.length===1)
      const current=rows[0]
      const receipts=await tx.query(receiptQuery,[JSON.stringify(['event:commit',worldId,eventId,String(revision)])])
      need(receipts.length<=1&&safe(current.revision)&&typeof current.status==='string'&&['candidate','committed','revoked','needsReview'].includes(current.status))
      if(!receipts.length)return {stage:'outcome',worldId,eventId,revision,status:'notRecorded',currentRevision:current.revision,currentStatus:current.status}
      need(receipts[0].result_id===eventId&&receipts[0].fingerprint===sha256Text(JSON.stringify(revision))&&current.status==='committed'&&current.revision===revision+1)
      const audit=await tx.query(candidateEventAuditSql,[worldId,eventId,revision,revision+1])
      need(audit.length===1&&audit[0].n===1)
      return {stage:'outcome',worldId,eventId,revision,status:'confirmed',currentRevision:current.revision,currentStatus:current.status}
    }
    await assertWritableWorld(tx,worldId)
    const current=await candidatePreview(tx,worldId,eventId,revision,now)
    if(request.stage==='preview'){
      need(Object.keys(request).sort().join(',')==='eventId,revision,stage,worldId')
      assertOwner();return {stage:'preview',projection:current}
    }
    need(request.stage==='confirm'&&Object.keys(request).sort().join(',')==='eventId,expected,revision,stage,worldId'
      &&equalDto(request.expected,current))
    const before=await tx.query(candidateEventEffectCountSql,[worldId,eventId]);need(before.length===1&&before[0].n===0)
    /** @type {Operation} */
    const scoped={transaction:async fn=>{assertOwner();const result=await fn(tx);assertOwner();return result},health:()=>{throw refused()}}
    const ack=await createKanataEventRepository(scoped,{id,clock:()=>now}).commitAcknowledged(worldId,eventId,revision)
    need(ack.id===eventId)
    const after=await tx.query(candidateEventPreviewSql,[worldId,eventId]),audit=await tx.query(candidateEventAuditSql,[worldId,eventId,revision,revision+1])
    const effects=await tx.query(candidateEventEffectCountSql,[worldId,eventId])
    need(after.length===1&&after[0].status==='committed'&&after[0].revision===revision+1&&audit.length===1&&audit[0].n===1
      &&effects.length===1&&effects[0].n===current.effects.length)
    assertOwner();return {stage:'confirm',worldId,eventId,revision:revision+1,effectCount:current.effects.length}
  })
}
